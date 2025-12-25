package ru.demvlad.plugins.fast_udp;

import com.getcapacitor.Logger;

public class FastUdp {

    public String echo(String value) {
        Logger.info("Echo", value);
        return value;
    }
}
