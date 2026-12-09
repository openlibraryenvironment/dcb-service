-- The data change log: who acted, from the transaction rather than the row; every audited
-- table on insert, update and delete; values kept with their JSON types; credentials never
-- logged; append-only.

-- timestamp to timestamptz reads each existing value in the session time zone, which is the
-- zone current_timestamp was converted to when it was written. Rewrites the table once.
alter table data_change_log
	add column actor_issuer varchar(512),
	add column actor_subject varchar(255),
	add column actor_system varchar(100),
	add column operation_id uuid,
	alter column change_category type varchar(200),
	alter column timestamp_logged type timestamptz;

create index idx_data_change_log_entity on data_change_log (entity_id, timestamp_logged desc);
create index idx_data_change_log_logged on data_change_log (timestamp_logged desc);
create index idx_data_change_log_operation on data_change_log (operation_id);

-- The same rule as HostLmsSecrets.isSecret; DataChangeLogSecretRuleTests holds them together
create or replace function audit_is_secret_key(setting text) returns boolean
language sql immutable as $$
	select right(lower(setting), 3) = 'key'
		or right(lower(setting), 5) = 'token'
		or lower(setting) in ('pin', 'pass')
		or right(lower(setting), 4) in ('-pin', '_pin')
		or right(lower(setting), 5) in ('-pass', '_pass')
		or position('secret' in lower(setting)) > 0
		or position('password' in lower(setting)) > 0
$$;

-- A credential with a value becomes {"set": true}, and {"set": true, "changed": true} where it
-- differs from the same setting in previous, so a credential change is visible without its value
create or replace function audit_mask_secrets(value jsonb, previous jsonb) returns jsonb
language plpgsql immutable as $$
declare
	result jsonb;
	entry record;
	earlier jsonb;
begin
	if jsonb_typeof(value) = 'object' then
		result := '{}'::jsonb;
		for entry in select * from jsonb_each(value) loop
			earlier := case when jsonb_typeof(previous) = 'object' then previous -> entry.key end;

			if audit_is_secret_key(entry.key)
				and entry.value <> 'null'::jsonb
				and not (jsonb_typeof(entry.value) = 'string' and btrim(entry.value #>> '{}') = '') then

				result := result || jsonb_build_object(entry.key,
					case when previous is not null and earlier is distinct from entry.value
						then '{"set": true, "changed": true}'::jsonb
						else '{"set": true}'::jsonb
					end);
			else
				result := result || jsonb_build_object(entry.key, audit_mask_secrets(entry.value, earlier));
			end if;
		end loop;
		return result;
	elsif jsonb_typeof(value) = 'array' then
		select coalesce(jsonb_agg(audit_mask_secrets(element, null) order by position), '[]'::jsonb)
			into result
			from jsonb_array_elements(value) with ordinality as elements(element, position);
		return result;
	end if;

	return value;
end;
$$;

-- What a log entry may hold of one column's value: a library system's credentials masked
create or replace function audit_logged_value(audited_table text, audited_column text,
	value jsonb, previous jsonb) returns jsonb
language sql immutable as $$
	select case when audited_table = 'host_lms' and audited_column = 'client_config'
		then audit_mask_secrets(value, previous)
		else value
	end
$$;

create or replace function audit_logged_row(audited_table text, audited_row jsonb) returns jsonb
language sql immutable as $$
	select case when audited_table = 'host_lms' and audited_row ? 'client_config'
		then jsonb_set(audited_row, '{client_config}', audit_mask_secrets(audited_row -> 'client_config', null))
		else audited_row
	end
$$;

-- Who acted, why and as part of what come from settings the application makes local to the
-- transaction (AuditedWrites). Until every path sets them, the row's own columns stand in.
--
-- No exception handler: a change that cannot be recorded does not happen.
create or replace function audit_trigger() returns trigger as $$
declare
	-- Bookkeeping, and status the service itself keeps: never a change by itself
	ignored constant text[] := array['date_created', 'date_updated', 'last_edited_by', 'reason',
		'change_category', 'change_reference_url', 'last_ping'];
	row_new jsonb;
	row_old jsonb;
	source jsonb;
	changes jsonb;
	new_values jsonb := '{}'::jsonb;
	old_values jsonb := '{}'::jsonb;
	column_name text;
	operation text;
begin
	if TG_OP <> 'INSERT' then
		row_old := to_jsonb(OLD);
	end if;
	if TG_OP <> 'DELETE' then
		row_new := to_jsonb(NEW);
	end if;
	source := coalesce(row_new, row_old);

	if TG_OP = 'UPDATE' then
		for column_name in select jsonb_object_keys(row_new) loop
			continue when column_name = any(ignored);

			if row_new -> column_name is distinct from row_old -> column_name then
				new_values := new_values || jsonb_build_object(column_name,
					audit_logged_value(TG_TABLE_NAME, column_name, row_new -> column_name, row_old -> column_name));
				old_values := old_values || jsonb_build_object(column_name,
					audit_logged_value(TG_TABLE_NAME, column_name, row_old -> column_name, null));
			end if;
		end loop;

		if new_values = '{}'::jsonb then
			return NEW;
		end if;

		changes := jsonb_build_object('new_values', new_values, 'old_values', old_values);
	else
		changes := audit_logged_row(TG_TABLE_NAME, source);
	end if;

	operation := nullif(current_setting('dcb.operation_id', true), '');

	insert into data_change_log (
		id, entity_id, entity_type, action_info, changes, timestamp_logged,
		last_edited_by, actor_issuer, actor_subject, actor_system,
		reason, change_category, change_reference_url, operation_id
	) values (
		gen_random_uuid(),
		(source ->> 'id')::uuid,
		TG_TABLE_NAME,
		TG_OP,
		changes,
		current_timestamp,
		coalesce(nullif(current_setting('dcb.actor_name', true), ''), source ->> 'last_edited_by'),
		nullif(current_setting('dcb.actor_issuer', true), ''),
		nullif(current_setting('dcb.actor_subject', true), ''),
		nullif(current_setting('dcb.actor_system', true), ''),
		coalesce(nullif(current_setting('dcb.change_reason', true), ''), source ->> 'reason'),
		coalesce(nullif(current_setting('dcb.change_category', true), ''), source ->> 'change_category'),
		coalesce(nullif(current_setting('dcb.change_reference_url', true), ''), source ->> 'change_reference_url'),
		-- Without one from the application, every row a transaction writes still shares an id
		coalesce(operation::uuid, lpad(to_hex(txid_current()), 32, '0')::uuid)
	);

	if TG_OP = 'DELETE' then
		return OLD;
	end if;
	return NEW;
end;
$$ language plpgsql;

-- Append-only, except to a purge, which says so for its own transaction
create or replace function data_change_log_append_only() returns trigger as $$
begin
	if TG_OP = 'DELETE' and current_setting('dcb.data_change_log_purge', true) = 'on' then
		return OLD;
	end if;

	raise exception 'data_change_log is append-only: % refused', TG_OP;
end;
$$ language plpgsql;

create trigger data_change_log_append_only
	before update or delete on data_change_log
	for each row execute function data_change_log_append_only();

-- The tables that had a gap. DataChangeLogCoverageTests checks every table carrying
-- last_edited_by has all three.
create trigger data_change_log_trigger_insert_update_host_lms
	after insert or update on host_lms
	for each row execute function audit_trigger();
create trigger data_change_log_trigger_delete_host_lms
	before delete on host_lms
	for each row execute function audit_trigger();

create trigger data_change_log_trigger_insert_update_consortium_contact
	after insert or update on consortium_contact
	for each row execute function audit_trigger();

create trigger data_change_log_trigger_insert_update_library_contact
	after insert or update on library_contact
	for each row execute function audit_trigger();

create trigger data_change_log_trigger_delete_person
	before delete on person
	for each row execute function audit_trigger();

create trigger data_change_log_trigger_delete_consortium
	before delete on consortium
	for each row execute function audit_trigger();

create trigger data_change_log_trigger_delete_functional_setting
	before delete on functional_setting
	for each row execute function audit_trigger();

create trigger data_change_log_trigger_insert_update_consortium_functional_setting
	after insert or update on consortium_functional_setting
	for each row execute function audit_trigger();
create trigger data_change_log_trigger_delete_consortium_functional_setting
	before delete on consortium_functional_setting
	for each row execute function audit_trigger();
