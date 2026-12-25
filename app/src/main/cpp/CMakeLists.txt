cmake_minimum_required(VERSION 3.22.1)
project(pulsempd_usb C)

add_library(pulsempd_usb SHARED usb_audio.c)
target_link_libraries(pulsempd_usb log dl)
target_compile_options(pulsempd_usb PRIVATE -Wall -Wextra -Werror)
