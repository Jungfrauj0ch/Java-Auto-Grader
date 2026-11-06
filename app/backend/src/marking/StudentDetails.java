package marking;

/* Student identity fields read from submission comments or derived from the submission name. */
public record StudentDetails(String orgDefinedId, String lastName, String firstName, String email) {
    public static final StudentDetails EMPTY = new StudentDetails("", "", "", "");

    /*
     * Removes upload labels and keeps the student's account name consistent across
     * runs.
     */
    public static String accountName(String username) {
        return username.trim().replaceFirst("^#", "").replaceFirst("^\\d{4}-\\d{4}-", "")
                .toLowerCase(java.util.Locale.ROOT);
    }

    /*
     * Reads header details and completes email addresses with the configured
     * domain.
     */
    public static StudentDetails fromSubmission(String username, String fullName, String headerEmail,
            String emailDomain) {
        String account = accountName(username);
        String firstName = fullName.trim();
        String lastName = "";
        if (firstName.isEmpty() || firstName.equalsIgnoreCase(account)) {
            String[] parts = account.split("\\.");
            firstName = parts[0];
            lastName = parts.length > 1 ? parts[1] : "";
        }
        String emailId = headerEmail.isBlank() ? account : headerEmail.trim();
        int at = emailId.indexOf('@');
        if (at >= 0) {
            emailId = emailId.substring(0, at);
        }
        String email = emailId + "@" + emailDomain;
        String id = java.util.UUID.nameUUIDFromBytes(
                ("autograder:student:" + account).getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
        return new StudentDetails(id, lastName, firstName, email);
    }
}
