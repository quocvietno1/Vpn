
cmake_minimum_required(VERSION 3.4.1)

project(vietmagic)

add_library( vietmagic
             SHARED
             src/main/jni/vietmagic/vietmagic.c
             src/main/jni/vietmagic/session.c
             src/main/jni/vietmagic/ip.c
             src/main/jni/vietmagic/tcp.c
             src/main/jni/vietmagic/udp.c
             src/main/jni/vietmagic/icmp.c
             src/main/jni/vietmagic/tls.c
             src/main/jni/vietmagic/dns.c
             src/main/jni/vietmagic/dhcp.c
             src/main/jni/vietmagic/pcap.c
             src/main/jni/vietmagic/util.c )

include_directories( src/main/jni/vietmagic/ )

find_library( log-lib
              log )

target_link_libraries( vietmagic
                       ${log-lib} )

target_link_options(vietmagic PRIVATE "-Wl,-z,max-page-size=16384")
