ALTER TABLE pub_target_lock
    ADD KEY idx_pub_lock_expiry (lock_state, lease_expire_at),
    ADD KEY idx_pub_lock_owner (publish_plan_id, lock_owner_id);
