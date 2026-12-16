-- Demo merchants for local runs, CI and the load test. Loaded only when db/seed is on the Flyway path
-- (see application.yml); in AWS, merchants are onboarded, not seeded.
insert into merchants (name, oauth_client_id)
select 'Demo merchant ' || upper(c), 'merchant-' || c
from unnest(array['a', 'b', 'c', 'd', 'e', 'f', 'g', 'h']) as c;
