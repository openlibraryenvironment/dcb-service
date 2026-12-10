-- Whether the borrower's virtual item was lent to the patron at their own library in pickup anywhere,
-- by DCB or as tracking read it; null for any other request, and for one with no loan seen there
ALTER TABLE patron_request ADD COLUMN loaned_at_patron_library boolean;

-- A pickup anywhere loan already made at the patron's own library before this column existed: its
-- virtual item there still reads LOANED. Without this, a copy returned at the patron's library
-- would never be seen as returned, and the request would stay LOANED
UPDATE patron_request
SET loaned_at_patron_library = true
WHERE active_workflow = 'RET-PUA'
	AND status_code = 'LOANED'
	AND local_item_status = 'LOANED';
