# `main` is the one component that may include any other, so the components this file uses -
# Wi-Fi, NimBLE, NVS, UART and the USB-Serial/JTAG driver - need no REQUIRES list of their own.
idf_component_register(SRCS "main.cpp"
                       INCLUDE_DIRS ".")

# `firmware/build.sh c3-ble` passes -D SENSOR_BLE_ONLY=1: the same firmware with its Wi-Fi half
# compiled out, for a board that is only asked to sweep advertisers.
if(SENSOR_BLE_ONLY)
  target_compile_definitions(${COMPONENT_LIB} PRIVATE SENSOR_BLE_ONLY=1)
endif()
