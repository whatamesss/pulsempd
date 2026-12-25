#include <jni.h>
#include <android/log.h>
#include <dlfcn.h>
#include <errno.h>
#include <limits.h>
#include <poll.h>
#include <pthread.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>
#include <sys/ioctl.h>
#include <sys/resource.h>
#include <linux/usbdevice_fs.h>

#define LOG_TAG "UsbAudio"
#define LOGE(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)

#define DATA_URBS 16
#define DATA_PACKETS_PER_URB 8
#define FEEDBACK_URBS 2
#define FRAME_BYTES 8 /* stereo, signed 32-bit little-endian */

typedef struct {
    struct usbdevfs_urb *urb;
    uint8_t *buffer;
    int submitted;
    int is_feedback;
    size_t queued_frames;
} IoUrb;

/* Platform binder lookup through libbinder_ndk, loaded lazily so devices
 * without the NDK binder library (older Android releases) still load this
 * library for USB audio. */
typedef struct AIBinder AIBinder;
typedef AIBinder *(*GetServiceFn)(const char *);
typedef jobject (*ToJavaBinderFn)(JNIEnv *, AIBinder *);
typedef void (*DecStrongFn)(AIBinder *);

static pthread_once_t binder_ndk_once = PTHREAD_ONCE_INIT;
static GetServiceFn get_service_fn;
static ToJavaBinderFn to_java_binder_fn;
static DecStrongFn dec_strong_fn;

static void load_binder_ndk(void) {
    void *library = dlopen("libbinder_ndk.so", RTLD_NOW | RTLD_LOCAL);
    if (library == NULL) return;
    get_service_fn = (GetServiceFn) dlsym(library, "AServiceManager_getService");
    to_java_binder_fn = (ToJavaBinderFn) dlsym(library, "AIBinder_toJavaBinder");
    dec_strong_fn = (DecStrongFn) dlsym(library, "AIBinder_decStrong");
    if (get_service_fn == NULL || to_java_binder_fn == NULL || dec_strong_fn == NULL) {
        get_service_fn = NULL;
        to_java_binder_fn = NULL;
        dec_strong_fn = NULL;
        dlclose(library);
    }
}

JNIEXPORT jobject JNICALL
Java_com_whatamesss_pulsempd_audio_BinderServiceNative_nativeGetService(
    JNIEnv *env,
    jobject thiz,
    jstring name
) {
    (void) thiz;
    if (env == NULL || name == NULL) return NULL;
    pthread_once(&binder_ndk_once, load_binder_ndk);
    if (get_service_fn == NULL || to_java_binder_fn == NULL || dec_strong_fn == NULL) {
        return NULL;
    }
    const char *utf = (*env)->GetStringUTFChars(env, name, NULL);
    if (utf == NULL) return NULL;
    AIBinder *binder = get_service_fn(utf);
    (*env)->ReleaseStringUTFChars(env, name, utf);
    if (binder == NULL) return NULL;
    jobject java_binder = to_java_binder_fn(env, binder);
    dec_strong_fn(binder);
    return java_binder;
}

typedef struct {
    int fd;
    int control_iface;
    int stream_iface;
    int alt;
    int out_addr;
    int feedback_addr;
    int clock_id;
    int max_packet;
    int control_claimed;
    int stream_claimed;
    int alt_set;

    uint8_t *ring;
    size_t ring_capacity;
    size_t ring_head;
    size_t ring_tail;
    size_t ring_count;
    size_t urb_frames;
    pthread_mutex_t ring_lock;

    pthread_t thread;
    int thread_started;
    volatile int stop;
    volatile int failed;

    volatile uint32_t feedback_q16;
    uint32_t nominal_q16;
    uint32_t fraction;
    int feedback_shift;

    IoUrb data_urbs[DATA_URBS];
    IoUrb feedback_urbs[FEEDBACK_URBS];
} UsbSink;

static int disconnect_claim(int fd, unsigned int iface) {
    struct usbdevfs_disconnect_claim claim;
    memset(&claim, 0, sizeof(claim));
    claim.interface = iface;
    if (ioctl(fd, USBDEVFS_DISCONNECT_CLAIM, &claim) < 0) return -errno;
    return 0;
}

static int set_alt(int fd, unsigned int iface, unsigned int alt) {
    struct usbdevfs_setinterface request;
    memset(&request, 0, sizeof(request));
    request.interface = iface;
    request.altsetting = alt;
    if (ioctl(fd, USBDEVFS_SETINTERFACE, &request) < 0) return -errno;
    return 0;
}

static int release_iface(int fd, unsigned int iface) {
    unsigned int number = iface;
    if (ioctl(fd, USBDEVFS_RELEASEINTERFACE, &number) < 0) return -errno;
    return 0;
}

static int connect_iface(int fd, unsigned int iface) {
    struct usbdevfs_ioctl request;
    memset(&request, 0, sizeof(request));
    request.ifno = (int) iface;
    request.ioctl_code = USBDEVFS_CONNECT;
    request.data = NULL;
    if (ioctl(fd, USBDEVFS_IOCTL, &request) < 0) {
        int err = -errno;
        return err == -EBUSY ? 0 : err;
    }
    return 0;
}

/* Reattach the kernel audio driver if a previous process died while holding
 * the interfaces. If the driver is already bound the ioctl returns EBUSY. */
static void connect_interfaces(int fd, int control_iface, int stream_iface) {
    if (stream_iface >= 0 && stream_iface != control_iface) {
        connect_iface(fd, (unsigned int) stream_iface);
    }
    if (control_iface >= 0) {
        connect_iface(fd, (unsigned int) control_iface);
    }
}

static int control_transfer(
    int fd, uint8_t type, uint8_t request, uint16_t value, uint16_t index,
    void *data, uint16_t length
) {
    struct usbdevfs_ctrltransfer transfer;
    memset(&transfer, 0, sizeof(transfer));
    transfer.bRequestType = type;
    transfer.bRequest = request;
    transfer.wValue = value;
    transfer.wIndex = index;
    transfer.wLength = length;
    transfer.timeout = 1000;
    transfer.data = data;
    if (ioctl(fd, USBDEVFS_CONTROL, &transfer) < 0) return -errno;
    return 0;
}

static int set_sample_rate(int fd, int control_iface, int clock_id, int rate) {
    uint8_t value[4] = {
        (uint8_t) (rate & 0xff),
        (uint8_t) ((rate >> 8) & 0xff),
        (uint8_t) ((rate >> 16) & 0xff),
        (uint8_t) ((rate >> 24) & 0xff),
    };
    uint16_t index = (uint16_t) ((clock_id << 8) | control_iface);
    int ret = control_transfer(fd, 0x21, 0x01, 0x0100, index, value, 4);
    if (ret < 0) return ret;

    uint8_t current[4] = {0, 0, 0, 0};
    ret = control_transfer(fd, 0xa1, 0x01, 0x0100, index, current, 4);
    if (ret < 0) return ret;
    uint32_t actual = (uint32_t) current[0] |
        ((uint32_t) current[1] << 8) |
        ((uint32_t) current[2] << 16) |
        ((uint32_t) current[3] << 24);
    return actual == (uint32_t) rate ? 0 : -EINVAL;
}

static void restore_interfaces(UsbSink *sink) {
    int released_control = 0;
    int released_stream = 0;

    if (sink->alt_set) {
        set_alt(sink->fd, (unsigned int) sink->stream_iface, 0);
        sink->alt_set = 0;
    }
    if (sink->stream_claimed) {
        if (release_iface(sink->fd, (unsigned int) sink->stream_iface) == 0) {
            released_stream = 1;
        }
        sink->stream_claimed = 0;
    }
    if (sink->control_claimed) {
        if (release_iface(sink->fd, (unsigned int) sink->control_iface) == 0) {
            released_control = 1;
        }
        sink->control_claimed = 0;
    }
    /* Rebind the kernel audio driver. Reconnecting the streaming interface
     * first is harmless; reconnecting the control interface makes
     * snd-usb-audio probe the whole device and create the card again. */
    if (released_stream) {
        connect_iface(sink->fd, (unsigned int) sink->stream_iface);
    }
    if (released_control) {
        connect_iface(sink->fd, (unsigned int) sink->control_iface);
    }
}

static int alloc_urb(IoUrb *io, int packets, int buffer_size, int feedback) {
    size_t urb_size = sizeof(struct usbdevfs_urb) +
        sizeof(struct usbdevfs_iso_packet_desc) * (size_t) packets;
    io->urb = (struct usbdevfs_urb *) calloc(1, urb_size);
    io->buffer = (uint8_t *) calloc(1, (size_t) buffer_size);
    if (io->urb == NULL || io->buffer == NULL) {
        free(io->urb);
        free(io->buffer);
        io->urb = NULL;
        io->buffer = NULL;
        return -1;
    }
    io->is_feedback = feedback;
    io->urb->type = USBDEVFS_URB_TYPE_ISO;
    io->urb->flags = USBDEVFS_URB_ISO_ASAP;
    io->urb->number_of_packets = packets;
    io->urb->buffer = io->buffer;
    io->urb->buffer_length = buffer_size;
    return 0;
}

static void free_urb(IoUrb *io) {
    free(io->urb);
    free(io->buffer);
    io->urb = NULL;
    io->buffer = NULL;
    io->submitted = 0;
}

static int submit_urb(UsbSink *sink, IoUrb *io) {
    if (ioctl(sink->fd, USBDEVFS_SUBMITURB, io->urb) < 0) return -errno;
    io->submitted = 1;
    return 0;
}

/* Caller holds sink->ring_lock. */
static size_t read_ring_unlocked(UsbSink *sink, uint8_t *destination, size_t frames) {
    size_t available = sink->ring_count;
    if (available > frames) available = frames;
    size_t first = sink->ring_capacity - sink->ring_head;
    if (first > available) first = available;
    if (first > 0) {
        memcpy(destination, sink->ring + sink->ring_head * FRAME_BYTES,
               first * FRAME_BYTES);
    }
    size_t second = available - first;
    if (second > 0) {
        memcpy(destination + first * FRAME_BYTES,
               sink->ring, second * FRAME_BYTES);
    }
    sink->ring_head = (sink->ring_head + available) % sink->ring_capacity;
    sink->ring_count -= available;
    return available;
}

/* Remove an URB's pending real audio from the latency total. */
static void clear_urb_frames(UsbSink *sink, IoUrb *io) {
    pthread_mutex_lock(&sink->ring_lock);
    if (sink->urb_frames >= io->queued_frames) {
        sink->urb_frames -= io->queued_frames;
    } else {
        sink->urb_frames = 0;
    }
    io->queued_frames = 0;
    pthread_mutex_unlock(&sink->ring_lock);
}

static uint32_t next_packet_frames(UsbSink *sink) {
    uint32_t total = sink->fraction + sink->feedback_q16;
    uint32_t frames = total >> 16;
    sink->fraction = total & 0xffffu;
    uint32_t maximum = (uint32_t) sink->max_packet / FRAME_BYTES;
    if (maximum == 0) maximum = 1;
    return frames > maximum ? maximum : frames;
}

static void fill_data_urb(UsbSink *sink, IoUrb *io) {
    unsigned int offset = 0;
    size_t real_frames = 0;
    pthread_mutex_lock(&sink->ring_lock);
    for (int i = 0; i < DATA_PACKETS_PER_URB; i++) {
        uint32_t frames = next_packet_frames(sink);
        uint32_t bytes = frames * FRAME_BYTES;
        uint8_t *packet = io->buffer + offset;
        memset(packet, 0, bytes);
        real_frames += read_ring_unlocked(sink, packet, frames);
        io->urb->iso_frame_desc[i].length = bytes;
        io->urb->iso_frame_desc[i].actual_length = 0;
        io->urb->iso_frame_desc[i].status = 0;
        offset += bytes;
    }
    io->queued_frames = real_frames;
    sink->urb_frames += real_frames;
    pthread_mutex_unlock(&sink->ring_lock);
    io->urb->endpoint = (unsigned char) sink->out_addr;
    io->urb->status = 0;
    io->urb->buffer = io->buffer;
    io->urb->buffer_length = (int) offset;
    io->urb->actual_length = 0;
    io->urb->start_frame = 0;
    io->urb->error_count = 0;
}

static void fill_feedback_urb(UsbSink *sink, IoUrb *io) {
    memset(io->buffer, 0, 4);
    io->urb->endpoint = (unsigned char) sink->feedback_addr;
    io->urb->status = 0;
    io->urb->buffer = io->buffer;
    io->urb->buffer_length = 4;
    io->urb->actual_length = 0;
    io->urb->start_frame = 0;
    io->urb->error_count = 0;
    io->urb->iso_frame_desc[0].length = 4;
    io->urb->iso_frame_desc[0].actual_length = 0;
    io->urb->iso_frame_desc[0].status = 0;
}

static void read_feedback(UsbSink *sink, IoUrb *io) {
    unsigned int length = io->urb->iso_frame_desc[0].actual_length;
    if (io->urb->status != 0 ||
        io->urb->iso_frame_desc[0].status != 0 ||
        length < 3) {
        return;
    }
    uint32_t value = (uint32_t) io->buffer[0] |
        ((uint32_t) io->buffer[1] << 8) |
        ((uint32_t) io->buffer[2] << 16);
    if (length >= 4) {
        value |= (uint32_t) io->buffer[3] << 24;
        value &= 0x0fffffffu;
    } else {
        value &= 0x00ffffffu;
    }
    if (value == 0) return;

    uint32_t nominal = sink->nominal_q16;
    uint32_t maximum = nominal + nominal / 2;
    if (sink->feedback_shift == INT_MIN) {
        int shift = 0;
        while (value < nominal - nominal / 4 && shift < 31) {
            value <<= 1;
            shift++;
        }
        while (value > maximum && shift > -31) {
            value >>= 1;
            shift--;
        }
        sink->feedback_shift = shift;
    } else if (sink->feedback_shift >= 0) {
        int shift = sink->feedback_shift;
        value = shift >= 32 ? 0 : value << shift;
    } else {
        int shift = -sink->feedback_shift;
        value = shift >= 32 ? 0 : value >> shift;
    }

    if (value >= nominal - nominal / 8 && value <= maximum) {
        sink->feedback_q16 = value;
    } else {
        sink->feedback_shift = INT_MIN;
    }
}

static IoUrb *find_urb(UsbSink *sink, void *urb) {
    for (int i = 0; i < DATA_URBS; i++) {
        if (sink->data_urbs[i].urb == urb) return &sink->data_urbs[i];
    }
    for (int i = 0; i < FEEDBACK_URBS; i++) {
        if (sink->feedback_urbs[i].urb == urb) return &sink->feedback_urbs[i];
    }
    return NULL;
}

static int any_submitted(UsbSink *sink) {
    for (int i = 0; i < DATA_URBS; i++) {
        if (sink->data_urbs[i].submitted) return 1;
    }
    for (int i = 0; i < FEEDBACK_URBS; i++) {
        if (sink->feedback_urbs[i].submitted) return 1;
    }
    return 0;
}

static int cancel_urbs(UsbSink *sink) {
    for (int i = 0; i < DATA_URBS; i++) {
        if (sink->data_urbs[i].submitted) {
            ioctl(sink->fd, USBDEVFS_DISCARDURB, sink->data_urbs[i].urb);
        }
    }
    for (int i = 0; i < FEEDBACK_URBS; i++) {
        if (sink->feedback_urbs[i].submitted) {
            ioctl(sink->fd, USBDEVFS_DISCARDURB, sink->feedback_urbs[i].urb);
        }
    }
    for (int tries = 0; tries < 2000 && any_submitted(sink); tries++) {
        for (;;) {
            void *urb = NULL;
            if (ioctl(sink->fd, USBDEVFS_REAPURBNDELAY, &urb) < 0) {
                if (errno == EINTR) continue;
                break;
            }
            if (urb == NULL) break;
            IoUrb *io = find_urb(sink, urb);
            if (io != NULL) {
                clear_urb_frames(sink, io);
                io->submitted = 0;
            }
        }
        if (any_submitted(sink)) usleep(1000);
    }
    return any_submitted(sink) ? 0 : 1;
}

static void fail_sink(UsbSink *sink) {
    sink->failed = 1;
    sink->stop = 1;
}

static void *urb_thread(void *argument) {
    UsbSink *sink = (UsbSink *) argument;
    /* Keep the refill thread ahead of UI and media decoding so the queued
     * isochronous URBs are resubmitted before they run dry. */
    if (setpriority(PRIO_PROCESS, 0, -19) < 0) {
        LOGE("Could not raise USB audio thread priority: %d", errno);
    }
    while (!sink->stop) {
        int reaped = 0;
        for (;;) {
            void *urb = NULL;
            if (ioctl(sink->fd, USBDEVFS_REAPURBNDELAY, &urb) < 0) {
                if (errno == EINTR) continue;
                if (errno != EAGAIN) fail_sink(sink);
                break;
            }
            if (urb == NULL) break;
            reaped = 1;
            IoUrb *io = find_urb(sink, urb);
            if (io == NULL) continue;
            clear_urb_frames(sink, io);
            io->submitted = 0;
            if (sink->stop) continue;

            if (io->is_feedback) {
                if (io->urb->status != 0) {
                    fail_sink(sink);
                    break;
                }
                read_feedback(sink, io);
                fill_feedback_urb(sink, io);
                if (submit_urb(sink, io) < 0) {
                    fail_sink(sink);
                    break;
                }
            } else {
                if (io->urb->status != 0) {
                    fail_sink(sink);
                    break;
                }
                fill_data_urb(sink, io);
                if (submit_urb(sink, io) < 0) {
                    clear_urb_frames(sink, io);
                    fail_sink(sink);
                    break;
                }
            }
        }
        if (sink->stop) break;
        if (!reaped) {
            struct pollfd poll_fd;
            poll_fd.fd = sink->fd;
            poll_fd.events = POLLOUT;
            poll_fd.revents = 0;
            int result = poll(&poll_fd, 1, 10);
            if (result < 0 && errno != EINTR) {
                fail_sink(sink);
            } else if (result > 0 &&
                       (poll_fd.revents & (POLLERR | POLLHUP | POLLNVAL))) {
                fail_sink(sink);
            }
        }
    }
    cancel_urbs(sink);
    return NULL;
}

static void free_sink(UsbSink *sink) {
    if (sink == NULL) return;
    for (int i = 0; i < DATA_URBS; i++) free_urb(&sink->data_urbs[i]);
    for (int i = 0; i < FEEDBACK_URBS; i++) free_urb(&sink->feedback_urbs[i]);
    free(sink->ring);
    pthread_mutex_destroy(&sink->ring_lock);
    free(sink);
}

static void close_sink(UsbSink *sink) {
    sink->stop = 1;
    if (sink->thread_started) {
        pthread_join(sink->thread, NULL);
        sink->thread_started = 0;
    }
    int drained = cancel_urbs(sink);
    restore_interfaces(sink);
    if (drained) {
        free_sink(sink);
    } else {
        /* The kernel still owns the URB structures; leaking is safer than
         * freeing memory that a late completion would write into. */
        LOGE("Leaving USB buffers allocated until the device is reaped");
    }
}

JNIEXPORT jint JNICALL
Java_com_whatamesss_pulsempd_usb_UsbAudioNative_ensureDriver(
    JNIEnv *env,
    jclass clazz,
    jint fd,
    jint control_iface,
    jint stream_iface
) {
    (void) env;
    (void) clazz;
    if (fd < 0 || control_iface < 0 || stream_iface < 0) return -EINVAL;
    connect_interfaces(fd, control_iface, stream_iface);
    return 0;
}

JNIEXPORT jlong JNICALL
Java_com_whatamesss_pulsempd_usb_UsbAudioNative_open(
    JNIEnv *env,
    jclass clazz,
    jint fd,
    jint control_iface,
    jint stream_iface,
    jint alt,
    jint out_addr,
    jint feedback_addr,
    jint clock_id,
    jint max_packet,
    jint rate
) {
    (void) env;
    (void) clazz;
    if (fd < 0 || control_iface < 0 || stream_iface < 0 || alt < 1 ||
        out_addr <= 0 || clock_id <= 0 || max_packet <= 0 ||
        rate < 8000 || rate > 384000) {
        return 0;
    }

    UsbSink *sink = (UsbSink *) calloc(1, sizeof(UsbSink));
    if (sink == NULL) return 0;
    sink->fd = fd;
    sink->control_iface = control_iface;
    sink->stream_iface = stream_iface;
    sink->alt = alt;
    sink->out_addr = out_addr;
    sink->feedback_addr = feedback_addr;
    sink->clock_id = clock_id;
    sink->max_packet = max_packet;
    sink->nominal_q16 = (uint32_t) ((((uint64_t) rate << 16) + 4000) / 8000);
    sink->feedback_q16 = sink->nominal_q16;
    sink->feedback_shift = INT_MIN;
    pthread_mutex_init(&sink->ring_lock, NULL);

    if (disconnect_claim(fd, (unsigned int) control_iface) < 0) {
        LOGE("Could not claim the audio control interface");
        goto fail;
    }
    sink->control_claimed = 1;
    if (stream_iface != control_iface) {
        if (disconnect_claim(fd, (unsigned int) stream_iface) < 0) {
            LOGE("Could not claim the audio streaming interface");
            goto fail;
        }
        sink->stream_claimed = 1;
    }

    if (set_alt(fd, (unsigned int) stream_iface, 0) < 0) {
        LOGE("Could not reset the streaming interface");
        goto fail;
    }
    if (set_sample_rate(fd, control_iface, clock_id, rate) < 0) {
        LOGE("Sample rate %d is not supported", rate);
        goto fail;
    }
    if (set_alt(fd, (unsigned int) stream_iface, (unsigned int) alt) < 0) {
        LOGE("Could not select the streaming interface");
        goto fail;
    }
    sink->alt_set = 1;

    sink->ring_capacity = (size_t) rate / 2; /* 500 ms */
    if (sink->ring_capacity < 4096) sink->ring_capacity = 4096;
    if (sink->ring_capacity > 262144) sink->ring_capacity = 262144;
    sink->ring = (uint8_t *) calloc(sink->ring_capacity, FRAME_BYTES);
    if (sink->ring == NULL) goto fail;

    for (int i = 0; i < DATA_URBS; i++) {
        if (alloc_urb(&sink->data_urbs[i], DATA_PACKETS_PER_URB,
                      max_packet * DATA_PACKETS_PER_URB, 0) < 0) {
            goto fail;
        }
        fill_data_urb(sink, &sink->data_urbs[i]);
        if (submit_urb(sink, &sink->data_urbs[i]) < 0) {
            LOGE("Could not submit an audio URB");
            goto fail;
        }
    }
    if (feedback_addr > 0) {
        for (int i = 0; i < FEEDBACK_URBS; i++) {
            if (alloc_urb(&sink->feedback_urbs[i], 1, 4, 1) < 0) goto fail;
            fill_feedback_urb(sink, &sink->feedback_urbs[i]);
            if (submit_urb(sink, &sink->feedback_urbs[i]) < 0) {
                LOGE("Could not submit the feedback URB");
                goto fail;
            }
        }
    }

    if (pthread_create(&sink->thread, NULL, urb_thread, sink) != 0) {
        LOGE("Could not start the USB audio thread");
        goto fail;
    }
    sink->thread_started = 1;
    return (jlong) (intptr_t) sink;

fail:
    close_sink(sink);
    return 0;
}

JNIEXPORT jint JNICALL
Java_com_whatamesss_pulsempd_usb_UsbAudioNative_write(
    JNIEnv *env,
    jclass clazz,
    jlong handle,
    jbyteArray data,
    jint offset,
    jint length
) {
    (void) clazz;
    UsbSink *sink = (UsbSink *) (intptr_t) handle;
    if (sink == NULL || sink->failed || data == NULL ||
        offset < 0 || length <= 0) {
        return -1;
    }
    jsize array_length = (*env)->GetArrayLength(env, data);
    if (offset > array_length || length > array_length - offset) return -1;

    size_t frames = (size_t) length / FRAME_BYTES;
    if (frames == 0) return 0;

    pthread_mutex_lock(&sink->ring_lock);
    if (sink->failed) {
        pthread_mutex_unlock(&sink->ring_lock);
        return -1;
    }
    size_t free_frames = sink->ring_capacity - sink->ring_count;
    if (frames > free_frames) frames = free_frames;
    size_t copied = 0;
    while (copied < frames) {
        size_t first = frames - copied;
        size_t until_end = sink->ring_capacity - sink->ring_tail;
        if (first > until_end) first = until_end;
        (*env)->GetByteArrayRegion(
            env, data, offset + (jsize) (copied * FRAME_BYTES),
            (jsize) (first * FRAME_BYTES),
            (jbyte *) (sink->ring + sink->ring_tail * FRAME_BYTES));
        sink->ring_tail = (sink->ring_tail + first) % sink->ring_capacity;
        sink->ring_count += first;
        copied += first;
    }
    pthread_mutex_unlock(&sink->ring_lock);
    return (jint) (copied * FRAME_BYTES);
}

JNIEXPORT jlong JNICALL
Java_com_whatamesss_pulsempd_usb_UsbAudioNative_pendingFrames(
    JNIEnv *env,
    jclass clazz,
    jlong handle
) {
    (void) env;
    (void) clazz;
    UsbSink *sink = (UsbSink *) (intptr_t) handle;
    if (sink == NULL) return 0;
    pthread_mutex_lock(&sink->ring_lock);
    jlong frames = (jlong) (sink->ring_count + sink->urb_frames);
    pthread_mutex_unlock(&sink->ring_lock);
    return frames;
}

JNIEXPORT void JNICALL
Java_com_whatamesss_pulsempd_usb_UsbAudioNative_flush(
    JNIEnv *env,
    jclass clazz,
    jlong handle
) {
    (void) env;
    (void) clazz;
    UsbSink *sink = (UsbSink *) (intptr_t) handle;
    if (sink == NULL) return;
    pthread_mutex_lock(&sink->ring_lock);
    sink->ring_head = 0;
    sink->ring_tail = 0;
    sink->ring_count = 0;
    pthread_mutex_unlock(&sink->ring_lock);
}

JNIEXPORT void JNICALL
Java_com_whatamesss_pulsempd_usb_UsbAudioNative_close(
    JNIEnv *env,
    jclass clazz,
    jlong handle
) {
    (void) env;
    (void) clazz;
    UsbSink *sink = (UsbSink *) (intptr_t) handle;
    if (sink == NULL) return;
    close_sink(sink);
}
