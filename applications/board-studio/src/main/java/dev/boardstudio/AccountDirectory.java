package dev.boardstudio;

/** Connects board moderator validation to the application's existing account directory. */
@FunctionalInterface
public interface AccountDirectory {
    boolean exists(String username);
}
