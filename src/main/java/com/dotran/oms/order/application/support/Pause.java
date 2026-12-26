package com.dotran.oms.order.application.support;

import java.time.Duration;

/** Waits on the calling thread. A port so that tests do not sleep. */
@FunctionalInterface
public interface Pause {

    void pause(Duration duration) throws InterruptedException;
}
