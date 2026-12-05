package dev.starterkit.integration;

import java.util.List;
import java.util.Optional;

import org.springframework.data.mongodb.core.MongoOperations;
import org.springframework.data.mongodb.core.query.Query;

/** Save and query mapped documents. Keep allowed filters, collection mapping and indexes in the application. */
public class MongoDocuments {
    private final MongoOperations mongo;

    public MongoDocuments(MongoOperations mongo) {
        this.mongo = mongo;
    }

    public <T> T save(T document) {
        return mongo.save(document);
    }

    public <T> Optional<T> findById(Object id, Class<T> type) {
        return Optional.ofNullable(mongo.findById(id, type));
    }

    public <T> List<T> find(Query query, Class<T> type, int limit) {
        if (limit < 1 || limit > 1000) {
            throw new IllegalArgumentException("Document query limit must be 1–1000");
        }
        return mongo.find(Query.of(query).limit(limit), type);
    }
}
