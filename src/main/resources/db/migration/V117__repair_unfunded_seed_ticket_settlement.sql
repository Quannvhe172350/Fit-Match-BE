-- The November community seed used a settlement status unknown to the application.
-- These tickets never received a payment or escrow. Preserve all funded records.
UPDATE tickets t
SET t.settlement_status = 'NONE'
WHERE t.created_by = 'fitmatch-community-20261117'
  AND t.settlement_status = 'PENDING'
  AND COALESCE(t.settlement_amount, 0) = 0
  AND t.settlement_pending_at IS NULL
  AND NOT EXISTS (SELECT 1 FROM payment_orders o WHERE o.ticket_id = t.id)
  AND NOT EXISTS (SELECT 1 FROM wallet_transactions w WHERE w.ticket_id = t.id)
  AND NOT EXISTS (
    SELECT 1
    FROM session_pt_addons a
    JOIN training_sessions s ON s.id = a.session_id
    WHERE s.ticket_id = t.id AND a.status IN ('APPLIED', 'REFUNDED')
  );
