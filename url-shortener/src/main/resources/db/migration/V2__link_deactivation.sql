-- Additive with a default, so existing rows stay active and the previous release can still run against it.
ALTER TABLE links ADD COLUMN active BOOLEAN DEFAULT TRUE NOT NULL;

-- Totals drifted because of lost updates. The event table was always complete, so rebuild from it.
UPDATE links SET click_count = (SELECT COUNT(*) FROM click_events WHERE click_events.code = links.code);
