package xyz.hustlytasker.clientchannel.channel;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.auth.service.EmailService;
import xyz.hustlytasker.auth.service.MailBrand;
import xyz.hustlytasker.clientchannel.api.ClientChannel;
import xyz.hustlytasker.clientchannel.api.ClientMessage;
import xyz.hustlytasker.clientchannel.api.ClientRecipient;
import xyz.hustlytasker.clientchannel.content.ClientMessageTexts;

/**
 * W5-C — email through the existing {@link EmailService} (Resend, or {@code NoOpEmailServiceImpl} when
 * {@code app.email.mock=true}, which the local profile — and so every test — keeps on). The sender is the agency's
 * ({@link MailBrand}, white-label aware), like the other client/guest emails.
 *
 * <p>Every client email carries an unsubscribe link: a recipient without one is SKIPPED, never mailed without it.
 */
@Component
public class EmailClientChannel implements ClientChannelSender {

    private final EmailService emailService;
    private final boolean mock;

    public EmailClientChannel(EmailService emailService, @Value("${app.email.mock:false}") boolean mock) {
        this.emailService = emailService;
        this.mock = mock;
    }

    @Override
    public ClientChannel channel() {
        return ClientChannel.EMAIL;
    }

    @Override
    public Outcome deliver(ClientMessage message, ClientRecipient recipient, ClientMessageTexts.Rendered content,
                           MailBrand brand) {
        if (recipient.email() == null || recipient.email().isBlank()) {
            return Outcome.skipped("no email address");
        }
        if (recipient.unsubscribeUrl() == null || recipient.unsubscribeUrl().isBlank()) {
            return Outcome.skipped("no unsubscribe link");
        }
        emailService.sendClientMessageEmail(recipient.email().trim(), content.subject(), content.paragraphs(),
                content.actionLabel(), content.actionUrl(), content.footnote(), recipient.unsubscribeUrl(), brand);
        return mock ? Outcome.mocked() : Outcome.sent();
    }
}
