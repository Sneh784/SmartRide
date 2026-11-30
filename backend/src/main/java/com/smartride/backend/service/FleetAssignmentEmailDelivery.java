package com.smartride.backend.service;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.MailException;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.annotation.Transactional;

@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty(name = "smartride.fleet-manager.assignment-email-enabled", havingValue = "true")
public class FleetAssignmentEmailDelivery {
    private final JdbcTemplate jdbc;
    private final EmailService emails;

    public FleetAssignmentEmailDelivery(JdbcTemplate jdbc, EmailService emails) {
        this.jdbc = jdbc;
        this.emails = emails;
    }

    @Scheduled(initialDelay = 30000, fixedDelay = 15000)
    @Transactional
    public void deliverNext() {
        var messages = jdbc.queryForList("""
                SELECT o.assignment_id, o.recipient_id, o.subject, o.message, u.email
                FROM fleet_assignment_email_outbox o
                JOIN users u ON u.id = o.recipient_id
                WHERE o.status IN ('PENDING','FAILED') AND o.next_attempt_at <= CURRENT_TIMESTAMP
                ORDER BY o.next_attempt_at, o.assignment_id, o.recipient_id
                LIMIT 1 FOR UPDATE OF o SKIP LOCKED
                """);
        if (messages.isEmpty()) return;

        var message = messages.get(0);
        Object assignment = message.get("assignment_id");
        Object recipient = message.get("recipient_id");
        try {
            emails.sendAssignmentEmail((String) message.get("email"), (String) message.get("subject"),
                    (String) message.get("message"));
            jdbc.update("""
                    UPDATE fleet_assignment_email_outbox SET status = 'SENT', attempts = attempts + 1,
                        last_error = NULL WHERE assignment_id = ? AND recipient_id = ?
                    """, assignment, recipient);
        } catch (MailException exception) {
            jdbc.update("""
                    UPDATE fleet_assignment_email_outbox SET status = 'FAILED', attempts = attempts + 1,
                        next_attempt_at = CURRENT_TIMESTAMP + LEAST(attempts + 1, 60) * INTERVAL '1 minute',
                        last_error = 'SMTP delivery failed'
                    WHERE assignment_id = ? AND recipient_id = ?
                    """, assignment, recipient);
        }
    }
}
