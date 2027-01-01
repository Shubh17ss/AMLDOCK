-- V95: a remote identity check link can be emailed to the person from AMLDOCK, once per link.
--
-- emailed_at is set before the message is handed over, so two people clicking at once send one. It
-- is cleared again if the message could not be sent.
ALTER TABLE eiv_check ADD COLUMN emailed_to VARCHAR(320);
ALTER TABLE eiv_check ADD COLUMN emailed_at TIMESTAMPTZ;
