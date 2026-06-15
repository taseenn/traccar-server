package org.traccar.whatsapp;

import org.traccar.notification.MessageException;

public interface WhatsappManager {

    void sendMessage(
        String destAddress, String message, boolean command) throws InterruptedException, MessageException;

}
