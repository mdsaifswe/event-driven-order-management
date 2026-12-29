-- Phase 1 baseline migration.
-- Domain tables will be added incrementally in subsequent phases:
--   Phase 2: products
--   Phase 3: orders, order_items, idempotency_keys
--   Phase 5: outbox_events, processed_events
SELECT 1;
