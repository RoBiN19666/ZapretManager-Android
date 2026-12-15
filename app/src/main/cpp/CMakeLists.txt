cmake_minimum_required(VERSION 3.22.1)

project(zapretnative C)

set(BYEDPI_DIR ${CMAKE_CURRENT_SOURCE_DIR}/byedpi)

# Без инициализированного сабмодуля линковка падает невнятным «undefined symbol
# main»: проверяем исходники заранее и говорим, что именно сделать.
if(NOT EXISTS ${BYEDPI_DIR}/main.c)
    message(FATAL_ERROR
        "Сабмодуль byedpi не инициализирован (${BYEDPI_DIR}/main.c отсутствует). "
        "Выполните: git submodule update --init --recursive")
endif()

# Исходники byedpi подключаются целиком, кроме Windows-службы.
file(GLOB BYEDPI_SRC ${BYEDPI_DIR}/*.c)
list(REMOVE_ITEM BYEDPI_SRC ${BYEDPI_DIR}/win_service.c)

add_library(zapretnative SHARED ${BYEDPI_SRC} zm_jni.c zm_tg_jni.c)

target_include_directories(zapretnative PRIVATE ${BYEDPI_DIR})

target_compile_options(zapretnative PRIVATE
    -std=c99 -O2 -Wall -Wno-unused -Wextra -Wno-unused-parameter)

# byedpi — сторонний код без наших правок. Его предупреждения относятся к
# форматам LOG-сообщений и атрибуту, которого нет в bionic clang. Гасим их
# только для файлов сабмодуля, чтобы предупреждения zm_jni.c/zm_tg_jni.c
# оставались видимыми и проверялись.
set_source_files_properties(${BYEDPI_SRC} PROPERTIES COMPILE_OPTIONS
    "-Wno-format;-Wno-sign-compare;-Wno-unknown-attributes")

# ANDROID_APP включает в byedpi ветки для Android (нет daemon(), другой путь сокетов).
target_compile_definitions(zapretnative PRIVATE ANDROID_APP)

target_link_libraries(zapretnative PRIVATE android log dl)

# В bionic нет daemon(); byedpi вызывает её в некоторых режимах.
target_link_options(zapretnative PRIVATE "-Wl,--wrap=daemon")

set(CMAKE_SHARED_LINKER_FLAGS "${CMAKE_SHARED_LINKER_FLAGS} -Wl,-z,max-page-size=16384")
