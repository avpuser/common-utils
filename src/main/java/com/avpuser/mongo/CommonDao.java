package com.avpuser.mongo;

import com.avpuser.mongo.encryption.EncryptedFieldIntrospector;
import com.avpuser.mongo.encryption.PiiEncryptionService;
import com.avpuser.mongo.encryption.exception.PiiEncryptionConfigException;
import com.avpuser.mongo.exception.DuplicateKeyException;
import com.avpuser.mongo.exception.EntityNotFoundException;
import com.avpuser.mongo.exception.VersionConflictException;
import com.avpuser.mongo.typeconverter.MongoObjectMapperFactory;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mongodb.ErrorCategory;
import com.mongodb.MongoBulkWriteException;
import com.mongodb.bulk.BulkWriteError;
import com.mongodb.client.MongoCursor;
import com.mongodb.client.MongoDatabase;
import com.mongodb.client.model.Collation;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.Sorts;
import com.mongodb.client.result.DeleteResult;
import com.mongodb.client.result.UpdateResult;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.bson.UuidRepresentation;
import org.bson.conversions.Bson;
import org.mongojack.JacksonMongoCollection;
import org.mongojack.MongoCollection;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Supplier;

public class CommonDao<T extends DbEntity> {

    private static final long LONG_QUERY_THRESHOLD_MS = 500;

    private final static Logger logger = LogManager.getLogger(CommonDao.class);

    protected final JacksonMongoCollection<T> mongoCollection;
    protected final MongoDatabase database;

    private final Class<T> type;
    private final Clock clock;
    private final String dbEntityName;

    /**
     * @throws PiiEncryptionConfigException if {@code type} declares any {@code @Encrypted} field -
     *                                       such entities must be constructed via
     *                                       {@link #CommonDao(MongoDatabase, Class, Clock, PiiEncryptionService)}
     *                                       instead. There is no safe default key to fall back to
     *                                       here: silently encrypting with a made-up key would
     *                                       write data that becomes permanently undecryptable the
     *                                       moment this key is gone (e.g. next JVM restart).
     */
    public CommonDao(MongoDatabase database, Class<T> type, Clock clock) {
        this(database, type, clock, requireNoEncryptedFields(type));
    }

    private static <T> PiiEncryptionService requireNoEncryptedFields(Class<T> type) {
        if (!EncryptedFieldIntrospector.scanEncryptedFields(type).isEmpty()) {
            throw new PiiEncryptionConfigException(
                    "Entity " + type.getName() + " declares @Encrypted field(s) but no PiiEncryptionService "
                            + "was provided. Use CommonDao(MongoDatabase, Class, Clock, PiiEncryptionService).");
        }
        return null;
    }

    /**
     * @param encryptionService backs any {@code @Encrypted} field on {@code type}; entities without
     *                          one are entirely unaffected regardless of which service is passed.
     *                          May be {@code null} only if {@code type} has no {@code @Encrypted} field.
     */
    public CommonDao(MongoDatabase database, Class<T> type, Clock clock, PiiEncryptionService encryptionService) {
        this.database = database;
        this.type = type;
        this.clock = clock;
        this.dbEntityName = type.getSimpleName();

        ObjectMapper objectMapper = MongoObjectMapperFactory.createObjectMapper(encryptionService);
        this.mongoCollection = JacksonMongoCollection.builder()
                .withObjectMapper(objectMapper)
                .build(database, type, UuidRepresentation.STANDARD);
    }

    public final Class<T> getType() {
        return type;
    }

    /**
     * Returns the MongoDB collection name used by this DAO (MongoJack/Codec).
     * Uses @MongoCollection(name) on the entity type if present; otherwise the type's simple name.
     */
    public final String getCollectionName() {
        MongoCollection ann = type.getAnnotation(MongoCollection.class);
        return ann != null ? ann.name() : type.getSimpleName();
    }

    private <R> R executeMeasuredQuery(String operationName, String details, Supplier<R> supplier) {
        long startNanos = System.nanoTime();
        try {
            R result = supplier.get();
            long durationMs = (System.nanoTime() - startNanos) / 1_000_000L;
            if (durationMs > LONG_QUERY_THRESHOLD_MS) {
                logger.warn("LONG QUERY: {}. entity={}, durationMs={}, details={}",
                        operationName, dbEntityName, durationMs, details);
            } else {
                logger.debug("QUERY: {}. entity={}, durationMs={}, details={}",
                        operationName, dbEntityName, durationMs, details);
            }
            return result;
        } catch (RuntimeException e) {
            long durationMs = (System.nanoTime() - startNanos) / 1_000_000L;
            logger.error("QUERY FAILED: {}. entity={}, durationMs={}, details={}",
                    operationName, dbEntityName, durationMs, details, e);
            throw e;
        }
    }

    private void executeMeasuredVoidQuery(String operationName, String details, Runnable runnable) {
        executeMeasuredQuery(operationName, details, () -> {
            runnable.run();
            return null;
        });
    }

    public final String insert(T entity) {
        Instant now = clock.instant();

        if (entity.getCreatedAt() == null) {
            entity.setCreatedAt(now);
        }
        if (entity.getUpdatedAt() == null) {
            entity.setUpdatedAt(now);
        }
        try {
            mongoCollection.insert(entity);
            logger.info("{} saved successfully. id={}", dbEntityName, entity.getId());
            return entity.getId();
        } catch (MongoBulkWriteException e) {
            List<BulkWriteError> errors = e.getWriteErrors();
            boolean isDuplicate = errors != null && errors.stream()
                    .anyMatch(err -> ErrorCategory.fromErrorCode(err.getCode()) == ErrorCategory.DUPLICATE_KEY);

            if (isDuplicate) {
                String message = String.format(
                        "Duplicate key error in collection '%s': document with id '%s' already exists",
                        dbEntityName,
                        entity.getId()
                );
                logger.warn(message);
                throw new DuplicateKeyException(message, e);
            }

            // If it’s not a duplicate, rethrow the original exception.
            throw e;
        }
    }


    private void verifyExistsAndVersionMatches(T entity) {
        Optional<T> dbEntityO = findById(entity.getId());
        if (dbEntityO.isEmpty()) {
            throw new EntityNotFoundException("No " + dbEntityName + " with id: " + entity.getId());
        }
        if (entity.getVersion() != dbEntityO.get().getVersion()) {
            throw new VersionConflictException("Version conflict for " + dbEntityName +
                    ". Possibly modified concurrently.");
        }
    }

    public final void update(T entity) {
        String id = entity.getId();
        verifyExistsAndVersionMatches(entity);

        Instant now = clock.instant();
        if (entity.getCreatedAt() == null) {
            entity.setCreatedAt(now);
        }
        entity.setUpdatedAt(now);

        long oldVersion = entity.getVersion();
        entity.setVersion(oldVersion + 1);

        UpdateResult result = tryVersionedUpdate(id, oldVersion, entity);

        if (result.getModifiedCount() > 0) {
            logSuccess(id);
            return;
        }

        if (oldVersion > 0) {
            throw new VersionConflictException("Version conflict for " + dbEntityName + " with id: " + id +
                    ". Possibly modified concurrently. Expected version: " + oldVersion);
        }

        // Inserts store version 0, so a versioned miss is not proof that the field is absent.
        // Replace a legacy document only while version is still missing.
        result = tryFallbackUpdateForLegacyEntity(id, entity);
        if (result.getModifiedCount() > 0) {
            logger.warn("Fallback used for entity without version: " + id);
            logSuccess(id);
            return;
        }

        // The atomic fallback missed. Classify the failure without using this read as a write guard.
        if (findById(id).isEmpty()) {
            throw new EntityNotFoundException("No " + dbEntityName + " with id: " + id);
        }
        throw new VersionConflictException("Version conflict for " + dbEntityName + " with id: " + id +
                ". Possibly modified concurrently. Expected version: " + oldVersion);
    }

    private UpdateResult tryVersionedUpdate(String id, long version, T entity) {
        return mongoCollection.replaceOne(
                Filters.and(
                        Filters.eq("_id", id),
                        Filters.eq("version", version)
                ),
                entity
        );
    }

    /**
     * Replaces a legacy document only when {@code version} is still absent.
     * The filter is atomic, so a concurrent writer that already stored a version cannot be overwritten.
     */
    private UpdateResult tryFallbackUpdateForLegacyEntity(String id, T entity) {
        return mongoCollection.replaceOne(
                Filters.and(
                        Filters.eq("_id", id),
                        Filters.exists("version", false)
                ),
                entity
        );
    }

    private void logSuccess(String id) {
        logger.info(dbEntityName + " updated successfully. " + id);
    }

    public final Optional<T> findById(String id) {
        if (id == null) {
            return Optional.empty();
        }
        return executeMeasuredQuery("findById", "id=" + id, () -> {
            Optional<T> entity = Optional.ofNullable(mongoCollection.findOneById(id));
            if (entity.isEmpty()) {
                logger.info("Entity of type " + dbEntityName + " not found for id: " + id);
            }
            return entity;
        });
    }

    public T findByIdOrThrow(String id) {
        return findById(id).orElseThrow(() ->
                new IllegalArgumentException("Entity of type " + dbEntityName + " not found for id: " + id));
    }


    public final List<T> findByIds(List<String> ids) {
        logger.info("Find " + dbEntityName + " by ids: " + ids);
        Bson filter = Filters.in("_id", ids);
        return executeMeasuredQuery("findByIds", "ids=" + ids, () -> {
            List<T> out = mongoCollection.find(filter).into(new ArrayList<>());
            return out;
        });
    }

    public void forEachEntity(Consumer<T> consumer) {
        executeMeasuredVoidQuery("forEachEntity", "consumer", () -> {
            try (MongoCursor<T> cursor = mongoCollection.find().iterator()) {
                while (cursor.hasNext()) {
                    T entity = cursor.next();
                    consumer.accept(entity);
                }
            }
        });
    }

    public List<T> findAll() {
        return executeMeasuredQuery("findAll", "", () -> {
            List<T> result = new ArrayList<>();
            try (MongoCursor<T> cursor = mongoCollection.find().iterator()) {
                while (cursor.hasNext()) {
                    result.add(cursor.next());
                }
            }
            return result;
        });
    }

    /**
     * Finds entities with optional filtering, sorting, and pagination.
     * <p>
     * ⚠ WARNING: This method is best suited for admin panels, dashboards, and exploratory tools.
     * Avoid using it in performance-critical production paths unless appropriate indexes exist for the filters and sorting.
     * </p>
     *
     * @param limit      Maximum number of documents to return. Must be > 0.
     * @param skip       Number of documents to skip for pagination. Use 0 for the first page.
     * @param filters    A map of field names to exact values to filter by. Combined with logical AND. Can be null or empty.
     * @param sortFields A map of field names to sort order (true = ascending, false = descending). Can be null or empty.
     * @return List of matched and sorted documents according to provided parameters.
     */
    public List<T> findWithFiltersAndSort(int limit, int skip,
                                          Map<String, Object> filters,
                                          Map<String, Boolean> sortFields) {
        if (!dbEntityName.equals("NotificationCampaign")) {
            logger.info("Find {} with limit={}, skip={}, filters={}, sortFields={}",
                    dbEntityName, limit, skip, filters, sortFields);
        } else {
            logger.debug("Find {} with limit={}, skip={}, filters={}, sortFields={}",
                    dbEntityName, limit, skip, filters, sortFields);
        }

        // 1. Validate limit
        if (limit <= 0) {
            throw new IllegalArgumentException("Limit must be > 0");
        }

        // 2. Build filter
        Bson filter = Filters.empty();
        if (filters != null && !filters.isEmpty()) {
            List<Bson> filterList = new ArrayList<>();
            for (Map.Entry<String, Object> entry : filters.entrySet()) {
                filterList.add(Filters.eq(entry.getKey(), entry.getValue()));
            }
            filter = Filters.and(filterList);
        }

        // 3. Build sort
        Bson sort = null;
        if (sortFields != null && !sortFields.isEmpty()) {
            List<Bson> sortList = new ArrayList<>();
            for (Map.Entry<String, Boolean> entry : sortFields.entrySet()) {
                sortList.add(entry.getValue()
                        ? Sorts.ascending(entry.getKey())
                        : Sorts.descending(entry.getKey()));
            }
            sort = Sorts.orderBy(sortList);
        }

        String details = String.format("limit=%d, skip=%d, filters=%s, sortFields=%s", limit, skip, filters, sortFields);
        final Bson filterForQuery = filter;
        final Bson sortForQuery = sort;
        return executeMeasuredQuery("findWithFiltersAndSort", details, () -> {
            // 4. Build query
            var baseQuery = mongoCollection.find(filterForQuery)
                    .limit(limit)
                    .skip(skip);
            var fetchQuery = sortForQuery != null ? baseQuery.sort(sortForQuery) : baseQuery;

            // 5. Fetch results
            List<T> result = new ArrayList<>();
            try (MongoCursor<T> cursor = fetchQuery.iterator()) {
                while (cursor.hasNext()) {
                    result.add(cursor.next());
                }
            }

            return result;
        });
    }

    public final Optional<T> findSingleBySpecification(LimitSpecification specification) {
        List<T> list = findBySpecification(specification);
        return switch (list.size()) {
            case 0 -> Optional.empty();
            case 1 -> Optional.of(list.getFirst());
            default -> throw new IllegalStateException("Expected at most one element, but found: " + list.size());
        };
    }

    public final List<T> findBySpecification(LimitSpecification specification) {
        if (!specification.getClass().getSimpleName().equals("LabReportByStatusSpecification")) {
            logger.info("Find {} by specification: {}", dbEntityName, specification);
        } else {
            logger.debug("Find {} by specification: {}", dbEntityName, specification);
        }

        Bson filter = specification.filter();
        Optional<Collation> collationO = specification.collation();

        String details = "specification=" + specification;
        return executeMeasuredQuery("findBySpecification", details, () -> {
            var findQuery = mongoCollection.find(filter)
                    .sort(specification.sort())
                    .limit(specification.getLimit())
                    .skip(specification.getSkip());

            if (collationO.isPresent()) {
                findQuery = findQuery.collation(collationO.get());
            }

            List<T> result = new ArrayList<>();
            try (MongoCursor<T> cursor = findQuery.iterator()) {
                while (cursor.hasNext()) {
                    result.add(cursor.next());
                }
            }

            return result;
        });
    }

    public final DeleteResult deleteBySpecification(LimitSpecification specification) {
        Bson filter = specification.filter();
        return executeMeasuredQuery("deleteBySpecification", "specification=" + specification, () -> {
            DeleteResult deleteResult = mongoCollection.deleteMany(filter);
            logger.info("Deleted in " + dbEntityName + " "
                    + deleteResult.getDeletedCount() + " documents by specification: " + specification);
            return deleteResult;
        });
    }

    public final boolean existsById(String id) {
        return findById(id).isPresent();
    }

    public final long countBySpecification(LimitSpecification specification) {
        Bson filter = specification.filter();
        return executeMeasuredQuery("countBySpecification", "specification=" + specification, () ->
                mongoCollection.countDocuments(filter));
    }

    public boolean deleteById(String id) {
        return executeMeasuredQuery("deleteById", "id=" + id, () -> {
            DeleteResult deleteResult = mongoCollection.removeById(id);
            boolean deleted = deleteResult.getDeletedCount() == 1;

            if (deleted) {
                logger.info("{} deleted successfully: {}", dbEntityName, id);
            } else {
                logger.warn("{} not deleted (possibly not found): {}", dbEntityName, id);
            }

            return deleted;
        });
    }

    public void deleteAll() {
        executeMeasuredVoidQuery("deleteAll", "filter=empty", () -> {
            DeleteResult deleteResult = mongoCollection.deleteMany(Filters.empty());
            logger.info("{} deleted successfully: {} documents", dbEntityName, deleteResult.getDeletedCount());
        });
    }

    public final long count() {
        return executeMeasuredQuery("count", "", mongoCollection::countDocuments);
    }

    /**
     * Finds entities with Bson filter, sorting, and pagination.
     * <p>
     * ⚠ WARNING: This method is best suited for admin panels, dashboards, and exploratory tools.
     * Avoid using it in performance-critical production paths unless appropriate indexes exist for the filters and sorting.
     * </p>
     *
     * @param limit      Maximum number of documents to return. Must be > 0.
     * @param skip       Number of documents to skip for pagination. Use 0 for the first page.
     * @param filter     Bson filter for querying. Can be null or Filters.empty().
     * @param sortFields A map of field names to sort order (true = ascending, false = descending). Can be null or empty.
     * @return List of matched and sorted documents according to provided parameters.
     */
    public List<T> findWithBsonFilterAndSort(int limit, int skip,
                                             Bson filter,
                                             Map<String, Boolean> sortFields) {
        return findWithBsonFilterAndSort(limit, skip, filter, sortFields, null);
    }

    /**
     * Same as {@link #findWithBsonFilterAndSort(int, int, Bson, Map)} with optional server-side
     * {@code maxTimeMS}. Null / non-positive {@code maxTimeMs} means no limit (unchanged default).
     */
    public List<T> findWithBsonFilterAndSort(int limit, int skip,
                                             Bson filter,
                                             Map<String, Boolean> sortFields,
                                             Long maxTimeMs) {
        // 1. Validate limit
        if (limit <= 0) {
            throw new IllegalArgumentException("Limit must be > 0");
        }

        // 2. Use provided filter or empty filter
        Bson finalFilter = (filter != null) ? filter : Filters.empty();

        // 3. Build sort
        Bson sort = null;
        if (sortFields != null && !sortFields.isEmpty()) {
            List<Bson> sortList = new ArrayList<>();
            for (Map.Entry<String, Boolean> entry : sortFields.entrySet()) {
                sortList.add(entry.getValue()
                        ? Sorts.ascending(entry.getKey())
                        : Sorts.descending(entry.getKey()));
            }
            sort = Sorts.orderBy(sortList);
        }

        String details = String.format("limit=%d, skip=%d, filter=%s, sortFields=%s, maxTimeMs=%s",
                limit, skip, finalFilter, sortFields, maxTimeMs);
        final Bson sortForQuery = sort;
        return executeMeasuredQuery("findWithBsonFilterAndSort", details, () -> {
            // 4. Build query
            var baseQuery = mongoCollection.find(finalFilter)
                    .limit(limit)
                    .skip(skip);
            if (maxTimeMs != null && maxTimeMs > 0) {
                baseQuery = baseQuery.maxTime(maxTimeMs, java.util.concurrent.TimeUnit.MILLISECONDS);
            }
            var fetchQuery = sortForQuery != null ? baseQuery.sort(sortForQuery) : baseQuery;

            // 5. Fetch results
            List<T> result = new ArrayList<>();
            try (MongoCursor<T> cursor = fetchQuery.iterator()) {
                while (cursor.hasNext()) {
                    result.add(cursor.next());
                }
            }

            return result;
        });
    }

    /**
     * Streams matching documents via a MongoDB cursor without materializing the full result set.
     * At most {@code batchSize} documents are buffered by the driver at a time.
     * <p>
     * The cursor is always closed (try-with-resources), including when {@code consumer} throws.
     * Consumer exceptions propagate after the cursor is closed; long runs may log
     * {@code LONG QUERY} via {@link #executeMeasuredVoidQuery} the same way as {@link #forEachEntity}.
     * Prefer indexed filters/sorts for admin exports and similar bulk reads.
     * </p>
     *
     * @param filter    Bson filter; null treated as empty
     * @param sort      Bson sort; null means natural order
     * @param limit     max documents to consume; null or &lt;= 0 means no limit
     * @param batchSize MongoDB cursor batch size; must be &gt; 0
     * @param consumer  called once per document; must not retain references across calls if memory matters
     */
    public void forEachWithBsonFilterAndSort(Bson filter,
                                             Bson sort,
                                             Integer limit,
                                             int batchSize,
                                             Consumer<T> consumer) {
        if (batchSize <= 0) {
            throw new IllegalArgumentException("batchSize must be > 0");
        }
        if (consumer == null) {
            throw new IllegalArgumentException("consumer must not be null");
        }
        Bson finalFilter = (filter != null) ? filter : Filters.empty();
        String details = String.format("limit=%s, batchSize=%d, filter=%s, sort=%s",
                limit, batchSize, finalFilter, sort);
        executeMeasuredVoidQuery("forEachWithBsonFilterAndSort", details, () -> {
            var query = mongoCollection.find(finalFilter).batchSize(batchSize);
            if (sort != null) {
                query = query.sort(sort);
            }
            if (limit != null && limit > 0) {
                query = query.limit(limit);
            }
            try (MongoCursor<T> cursor = query.iterator()) {
                while (cursor.hasNext()) {
                    consumer.accept(cursor.next());
                }
            }
        });
    }

    /**
     * Counts documents matching the provided Bson filter.
     *
     * @param filter Bson filter for querying. Can be null or Filters.empty().
     * @return Count of documents matching the filter.
     */
    public long countWithBsonFilter(Bson filter) {
        return countWithBsonFilter(filter, null);
    }

    /**
     * Same as {@link #countWithBsonFilter(Bson)} with optional server-side {@code maxTimeMS}.
     * Null / non-positive {@code maxTimeMs} means no limit (unchanged default).
     */
    public long countWithBsonFilter(Bson filter, Long maxTimeMs) {
        Bson finalFilter = (filter != null) ? filter : Filters.empty();
        String details = "filter=" + finalFilter + ", maxTimeMs=" + maxTimeMs;
        return executeMeasuredQuery("countWithBsonFilter", details, () -> {
            if (maxTimeMs != null && maxTimeMs > 0) {
                com.mongodb.client.model.CountOptions options = new com.mongodb.client.model.CountOptions()
                        .maxTime(maxTimeMs, java.util.concurrent.TimeUnit.MILLISECONDS);
                return mongoCollection.countDocuments(finalFilter, options);
            }
            return mongoCollection.countDocuments(finalFilter);
        });
    }

    /**
     * Returns distinct values for a field matching the optional filter.
     *
     * @param fieldName   field to get distinct values for
     * @param filter      optional Bson filter, can be null
     * @param resultClass class of the result values (e.g. String.class for userId)
     * @return list of distinct values
     */
    public <R> List<R> distinct(String fieldName, Bson filter, Class<R> resultClass) {
        Bson finalFilter = (filter != null) ? filter : Filters.empty();
        String details = String.format("fieldName=%s, filter=%s, resultClass=%s", fieldName, finalFilter, resultClass);
        return executeMeasuredQuery("distinct", details, () -> {
            List<R> result = new ArrayList<>();
            mongoCollection.distinct(fieldName, finalFilter, resultClass).into(result);
            return result;
        });
    }

    /**
     * Runs an aggregation pipeline and returns raw documents.
     * Use for custom aggregations that output non-entity documents (e.g. $group).
     *
     * @param pipeline aggregation pipeline stages
     * @return list of result documents
     */
    public List<org.bson.Document> runAggregation(List<Bson> pipeline) {
        return runAggregation(pipeline, null);
    }

    /**
     * Runs an aggregation pipeline and returns raw documents.
     * When {@code maxTimeMs} is non-null and &gt; 0, applies MongoDB {@code maxTimeMS}
     * to this aggregation only (other callers of {@link #runAggregation(List)} are unchanged).
     *
     * @param pipeline  aggregation pipeline stages
     * @param maxTimeMs optional server-side time limit in milliseconds; null or &lt;= 0 means no limit
     * @return list of result documents
     */
    public List<org.bson.Document> runAggregation(List<Bson> pipeline, Long maxTimeMs) {
        String details = "pipeline=" + pipeline + ", maxTimeMs=" + maxTimeMs;
        return executeMeasuredQuery("runAggregation", details, () -> {
            var iterable = database.getCollection(getCollectionName()).aggregate(pipeline);
            if (maxTimeMs != null && maxTimeMs > 0) {
                iterable = iterable.maxTime(maxTimeMs, java.util.concurrent.TimeUnit.MILLISECONDS);
            }
            return iterable.into(new ArrayList<>());
        });
    }

}
