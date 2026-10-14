/**
 * Role-based access control: {@link rbac.Role roles} grant {@link rbac.Permission permissions}, each
 * {@link rbac.User user} covers a set of {@link rbac.CourseSection course sections}, and
 * {@link rbac.AccessPolicy} combines the two for the web dashboard, the Swing GUI and the CLI.
 * Users and sections are read from CSV files configured in {@link rbac.AccessSettings}.
 */
package rbac;
