-- Admin adjusts these runtime caps through /api/admin/system-configs/{key}.
-- Start at the whole-VND storage ceiling, preserving the current catalog.
-- Changes apply to ticket type creation, edits and publication; sold tickets
-- retain their existing price snapshots.
insert into system_configs (config_key, config_value, description, created_at)
values ('gym.pricing.max-ticket-price', '9999999999',
        'Giá vé tối đa cho cả vé/gói tập (VND), áp dụng chung cho mọi gym khi tạo, sửa hoặc đăng bán.',
        utc_timestamp()),
       ('gym.pricing.max-pt-surcharge-per-day', '9999999999',
        'Phụ phí PT tối đa mỗi ngày tập (VND), áp dụng chung cho mọi gym khi tạo, sửa hoặc đăng bán vé.',
        utc_timestamp());
