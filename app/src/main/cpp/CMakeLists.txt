cmake_minimum_required(VERSION 3.22.1)
project("directamp_usb" C)

add_library(
    directamp_usb
    SHARED
    directamp_usb.c
)

find_library(
    log-lib
    log
)

target_link_libraries(
    directamp_usb
    ${log-lib}
)
