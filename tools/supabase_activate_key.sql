-- Chay 1 lan trong Supabase Dashboard > SQL Editor.
-- Ham nay cho app User kich hoat key (do app admin tao) ma khong can dang nhap admin.
--
-- Kiem tra kieu cot device_ids truoc khi chay:
--   select data_type from information_schema.columns
--    where table_name = 'keys' and column_name = 'device_ids';
-- Ham ho tro ca jsonb lan text[].

-- Xoa phien ban cu (2 tham so) neu co
drop function if exists public.activate_key(text, text);

create or replace function public.activate_key(p_key text, p_device text, p_app text)
returns jsonb
language plpgsql
security definer
set search_path = public
as $$
declare
    k          record;
    v_expires  timestamptz;
    v_devices  jsonb;
    v_col_type text;
    v_config   text;
begin
    select * into k
      from public.keys
     where upper(replace(key, ' ', '')) = upper(replace(trim(p_key), ' ', ''))
     limit 1
       for update;

    if not found then
        return jsonb_build_object('status', 'invalid');
    end if;

    -- Key chi dung duoc cho dung loai app da tao ra no:
    --   p_app = 'vpn'   -> chi key cua muc VPN (key '*' KHONG dung duoc)
    --   p_app = 'files' -> key cua muc file; key '*' dung cho tat ca tru VPN
    if p_app = 'vpn' then
        if coalesce(k.item_name, '') = '*' or
           not exists (select 1 from public.items i
                        where i.name = k.item_name and i.file_role = 'vpn') then
            return jsonb_build_object('status', 'wrong_app', 'item_name', k.item_name);
        end if;
    else
        if coalesce(k.item_name, '') <> '*' and
           not exists (select 1 from public.items i
                        where i.name = k.item_name and i.file_role in ('main', 'original')) then
            return jsonb_build_object('status', 'wrong_app', 'item_name', k.item_name);
        end if;
    end if;

    -- Kich hoat lan dau: bat dau tinh gio tu luc dung key
    if k.activated_at is null then
        v_expires := now() + (coalesce(k.duration_hours, 24) || ' hours')::interval;
        update public.keys
           set activated_at = now(),
               expires_at = v_expires
         where id = k.id;
        k.activated_at := now();
        k.expires_at := v_expires;
    end if;

    -- Het han
    if k.expires_at is not null and k.expires_at < now() then
        return jsonb_build_object('status', 'expired',
                                  'expires_at', k.expires_at,
                                  'item_name', k.item_name);
    end if;

    -- Gioi han thiet bi
    v_devices := coalesce(to_jsonb(k.device_ids), '[]'::jsonb);
    if not (v_devices ? p_device) then
        if jsonb_array_length(v_devices) >= coalesce(k.max_devices, 1) then
            return jsonb_build_object('status', 'device_limit',
                                      'expires_at', k.expires_at,
                                      'item_name', k.item_name);
        end if;

        select data_type into v_col_type
          from information_schema.columns
         where table_schema = 'public' and table_name = 'keys' and column_name = 'device_ids';

        if v_col_type = 'ARRAY' then
            execute 'update public.keys set device_ids = array_append(coalesce(device_ids, ''{}''::text[]), $1) where id = $2'
              using p_device, k.id;
        elsif v_col_type = 'json' then
            update public.keys
               set device_ids = (v_devices || to_jsonb(p_device))::json
             where id = k.id;
        else
            update public.keys
               set device_ids = v_devices || to_jsonb(p_device)
             where id = k.id;
        end if;
    end if;

    -- File config.xml cua muc VPN (moi nhat)
    select i.file_url into v_config
      from public.items i
     where i.file_role = 'vpn'
       and (coalesce(k.item_name, '') = '*' or i.name = k.item_name)
     order by i.created_at desc
     limit 1;

    return jsonb_build_object('status', 'ok',
                              'expires_at', k.expires_at,
                              'item_name', k.item_name,
                              'key', k.key,
                              'config_url', coalesce(v_config, ''));
end;
$$;

revoke all on function public.activate_key(text, text, text) from public;
grant execute on function public.activate_key(text, text, text) to anon, authenticated;

-- Test nhanh (thay bang key that):
-- select public.activate_key('AAAA-BBBB-CCCC-DDDD', 'test-device', 'vpn');
