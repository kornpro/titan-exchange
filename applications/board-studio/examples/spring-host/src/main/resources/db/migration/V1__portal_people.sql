-- The portal owns its login accounts and profile data.
CREATE TABLE portal_people (
    login_name varchar(40) PRIMARY KEY,
    display_name varchar(80) NOT NULL,
    encoded_password text NOT NULL,
    access_role varchar(12) NOT NULL CHECK (access_role IN ('ADMIN', 'MEMBER'))
);
