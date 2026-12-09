package dev.boardstudio;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;

@Mapper
interface StandaloneAccounts extends AccountDirectory {
    @Override
    @Select("SELECT EXISTS (SELECT 1 FROM accounts WHERE username = #{username})")
    boolean exists(String username);

    @Select("SELECT username, password_hash, admin FROM accounts WHERE username = #{username}")
    Account account(String username);

    @Insert("""
            INSERT INTO accounts (username, password_hash, admin)
            VALUES (#{username}, #{passwordHash}, #{admin})
            ON CONFLICT (username) DO NOTHING
            """)
    int createAccount(String username, String passwordHash, boolean admin);

    record Account(String username, String passwordHash, boolean admin) {}
}
