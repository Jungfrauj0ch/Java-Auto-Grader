package rbac;

/** Thrown when a user tries something their role or section scope does not allow. */
public class AccessDeniedException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final transient Permission permission;

    public AccessDeniedException(Permission permission, String message) {
        super(message);
        this.permission = permission;
    }

    /** The permission that was missing, or null when the request was outside the user's sections. */
    public Permission permission() {
        return permission;
    }
}
