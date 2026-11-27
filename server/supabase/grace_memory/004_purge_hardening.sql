-- grace_memory 004: purge hardening (audit 2026-11-27). Additive only: ADD COLUMN IF NOT EXISTS + CREATE OR REPLACE (owner and grants are kept).
--  * memory_remember rejects ANY tombstoned id with bad_entry (previously only another owner's), so a replayed remember cannot resurrect purged content.
--    The app already drops a queued op on bad_entry; no new error code.
--  * memory_remember stores the conflict result on the row, so a retry of the same id returns conflict:true again. Old rows stay NULL (old behaviour).
--  The column also appears in memory_recall/history/changes/export rows (to_jsonb); clients ignore unknown keys.

alter table grace_memory.memory_entries add column if not exists remember_result jsonb;

create or replace function grace_memory.memory_remember(p_entry jsonb, p_supersede_id uuid default null) returns jsonb
  language plpgsql security definer set search_path = pg_catalog, grace_memory, extensions as $$
declare
  v_uid uuid := grace_memory._caller_user_id();
  v_id uuid; v_type text; v_subject text; v_key text; v_body text; v_source text;
  v_occurred timestamptz; v_from timestamptz;
  v_target grace_memory.memory_entries;
  v_head uuid; v_n int; v_stored jsonb; v_result jsonb;
begin
  begin
    if jsonb_typeof(p_entry) is distinct from 'object' then raise exception 'x'; end if;
    v_id := (p_entry ->> 'id')::uuid;
    v_type := p_entry ->> 'type';
    v_subject := btrim(p_entry ->> 'subject');
    v_key := grace_memory._subject_key(v_subject);
    v_body := p_entry ->> 'body';
    v_source := btrim(p_entry ->> 'source');
    v_occurred := (p_entry ->> 'occurred_at')::timestamptz;
    v_from := coalesce((p_entry ->> 'valid_from')::timestamptz, now());
    if v_id is null
       or v_type is null or v_type not in ('fact','preference','event','place','note')
       or coalesce(v_subject, '') = '' or char_length(v_subject) > 200
       or char_length(coalesce(v_key, '')) not between 1 and 200
       or coalesce(btrim(v_body), '') = '' or char_length(v_body) > 8000
       or coalesce(v_source, '') = '' or char_length(v_source) > 100
    then raise exception 'x'; end if;
  exception when others then
    raise exception 'bad_entry';
  end;
  -- a row can never supersede itself (would create a chain cycle)
  if p_supersede_id = v_id then raise exception 'bad_entry'; end if;
  -- ids are globally unique and a purge is final: no tombstoned id (any owner) can be remembered again, so a replayed old remember cannot resurrect purged content
  if exists (select 1 from grace_memory.purged_ids where id = v_id) then
    raise exception 'bad_entry';
  end if;

  insert into grace_memory.memory_entries(id, user_id, type, subject, subject_key, body, occurred_at, valid_from, source)
  values (v_id, v_uid, v_type, v_subject, v_key, v_body, v_occurred, v_from, v_source)
  on conflict (id) do nothing;
  get diagnostics v_n = row_count;

  if v_n = 0 then
    -- same id again: idempotent only for the owner's own row; never touch another user's id.
    -- A retry (lost response) gets the stored result back; rows created before 004 have NULL and answer conflict:false as before.
    select remember_result into v_stored from grace_memory.memory_entries where id = v_id and user_id = v_uid;
    if not found then raise exception 'bad_entry'; end if;
    return coalesce(v_stored, jsonb_build_object('conflict', false, 'id', v_id));
  end if;

  if p_supersede_id is null then
    return jsonb_build_object('conflict', false, 'id', v_id);
  end if;

  select * into v_target from grace_memory.memory_entries
   where id = p_supersede_id and user_id = v_uid for update;
  if found and v_target.status = 'active' then
    update grace_memory.memory_entries
       set valid_to = v_from, status = 'superseded', superseded_by = v_id
     where id = v_target.id;
    update grace_memory.memory_entries set supersedes = v_target.id where id = v_id;
    return jsonb_build_object('conflict', false, 'id', v_id);
  end if;

  -- target gone/not active: keep the new entry active, close nothing, point at the current head if any
  if found then
    -- follow superseded_by forward to the current active head (null if the chain ends invalidated)
    -- plain UNION (not ALL): a revisited row is dropped, so even a pre-existing cycle terminates
    with recursive f(id, nxt, st) as (
      select e.id, e.superseded_by, e.status from grace_memory.memory_entries e where e.id = v_target.superseded_by and e.user_id = v_uid
      union
      select e.id, e.superseded_by, e.status from f join grace_memory.memory_entries e on e.id = f.nxt and e.user_id = v_uid
       where f.st <> 'active'
    )
    select id into v_head from f where st = 'active' limit 1;
  end if;
  v_result := jsonb_build_object('conflict', true, 'head_id', v_head, 'id', v_id);
  update grace_memory.memory_entries set remember_result = v_result where id = v_id;
  return v_result;
end $$;
