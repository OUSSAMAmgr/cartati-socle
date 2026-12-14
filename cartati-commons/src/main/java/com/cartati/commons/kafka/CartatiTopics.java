package com.cartati.commons.kafka;

import java.util.ArrayList;
import java.util.List;

import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.KafkaAdmin;

/**
 * Noms des topics (contrat {@code contracts/events.yaml}) et déclaration des topics par les services : le broker
 * de l'environnement commun refuse l'auto-création, une faute de frappe ne crée donc jamais de topic fantôme.
 * Chaque topic est déclaré avec son topic de lettres mortes {@code <topic>.DLT}.
 */
public final class CartatiTopics {

    /** Reversal demandé par le switch à l'émetteur (timeout, réponse perdue, annulation commerçant). */
    public static final String PAYMENT_REVERSAL = "payment.reversal";
    /** Nouveau statut d'une transaction, publié par son responsable (switch ou émetteur). */
    public static final String PAYMENT_STATUS = "payment.status";
    /** Fichier de compensation prêt, publié par le switch pour l'émetteur (clé = fileId, lot L14). */
    public static final String CLEARING_FILE_READY = "clearing.file.ready";
    /** Suffixe des topics de lettres mortes (messages en échec après les reprises). */
    public static final String DLT_SUFFIX = ".DLT";

    private final CartatiKafkaProperties.Topics settings;

    public CartatiTopics(CartatiKafkaProperties properties) {
        this.settings = properties.topics();
    }

    /** À exposer comme bean : {@code @Bean KafkaAdmin.NewTopics topics(CartatiTopics t) { return t.declare(...); }}. */
    public KafkaAdmin.NewTopics declare(String... topics) {
        List<NewTopic> declared = new ArrayList<>();
        for (String topic : topics) {
            declared.add(TopicBuilder.name(topic).partitions(settings.partitions()).replicas(settings.replicas()).build());
            declared.add(TopicBuilder.name(topic + DLT_SUFFIX).partitions(settings.partitions())
                    .replicas(settings.replicas()).build());
        }
        return new KafkaAdmin.NewTopics(declared.toArray(NewTopic[]::new));
    }
}
