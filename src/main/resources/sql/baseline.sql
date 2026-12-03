-- One validated merchant snapshot. Inputs contain only rows visible at the supplied cutoff.
WITH params AS (SELECT CAST(? AS timestamptz) AS cutoff),
p_rank AS (
    SELECT p.*, dense_rank() OVER (PARTITION BY key ORDER BY version DESC) AS revision
    FROM baseline_platform p
), p AS (
    SELECT key,count(*) AS n,min(status) AS status,min(gross) AS gross,min(currency) AS currency,
           min(business_at) + interval '24 hours' AS due
    FROM p_rank WHERE revision=1 GROUP BY key
), b AS (
    SELECT key,count(*) AS n,min(status) AS status,min(net) AS net,min(fee) AS fee,
           min(currency) AS currency,min(settled_at) AS settled
    FROM baseline_bank GROUP BY key
), classified AS (
    SELECT coalesce(p.key,b.key) AS key,
        CASE WHEN p.n>1 OR b.n>1 THEN 'DUPLICATE'
             WHEN p.key IS NULL THEN 'MISSING_PLATFORM'
             WHEN p.status<>'CAPTURED' THEN CASE WHEN b.key IS NULL THEN 'MATCHED' ELSE 'STATUS_MISMATCH' END
             WHEN b.status='REJECTED' THEN 'STATUS_MISMATCH'
             WHEN b.key IS NULL OR b.status='PROCESSING' THEN
                 CASE WHEN params.cutoff<p.due THEN 'PENDING_SETTLEMENT' ELSE 'MISSING_BANK' END
             WHEN p.currency<>b.currency THEN 'CURRENCY_MISMATCH'
             WHEN p.gross::numeric-b.net-b.fee<>0 THEN 'AMOUNT_MISMATCH'
             ELSE 'MATCHED' END AS classification,
        CASE WHEN p.n=1 AND b.n=1 AND p.status='CAPTURED' AND b.status='SETTLED' AND p.currency=b.currency
             THEN p.gross::numeric-b.net-b.fee END AS difference_minor,
        coalesce(p.n=1 AND b.n=1 AND p.status='CAPTURED' AND b.status='SETTLED' AND b.settled>p.due,false) AS late
    FROM p FULL JOIN b USING(key) CROSS JOIN params
)
SELECT key,classification,difference_minor,late FROM classified ORDER BY key
