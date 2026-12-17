package dev.spotlock.notification;

interface EmailSender {
    void send(String recipient, String ticketUrl, String calendar);
}
