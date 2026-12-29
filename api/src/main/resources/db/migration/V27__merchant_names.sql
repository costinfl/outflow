-- CP9.4: the user's own name for a shop. display_name is what every screen shows; when user_named it is the user's and
-- no recomputation touches it. The name from the statement is always recomputable from the key.
ALTER TABLE merchant ADD COLUMN user_named boolean NOT NULL DEFAULT false;
