package dev.spotlock.notification;

interface EmailSender {
    void send(String recipient, Message message);

    record Message(String subject, String plain, String html, String calendar) {}
}
