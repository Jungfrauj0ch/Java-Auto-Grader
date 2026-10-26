package model;

public enum AnomalyType {
    UNSUPPORTED_ARCHIVE("Submission is not a .zip file"),
    INVALID_ZIP("Zip file is corrupt or unreadable"),
    INVALID_USERNAME("Zip name does not look like a username"),
    DUPLICATE_USERNAME("Another submission in this batch already uses this username"),
    NO_QUESTION_FOLDERS("No question folders found anywhere in the zip"),
    MISSING_USERNAME_FOLDER("Question folders sit directly in the zip, no username folder"),
    PLACEHOLDER_FOLDER_NAME("Folder was not renamed from the resource folder name"),
    WRONG_FOLDER_NAME("Username folder name does not match the zip name"),
    EXTRA_NESTING("Question folders are nested deeper than expected"),
    WRONG_QUESTION_FOLDER_CASE("Question folder name has the wrong letter case"),
    MISSING_QUESTION_FOLDER("Question folder is missing"),
    EMPTY_QUESTION_FOLDER("Question folder contains no submitted files"),
    MISPLACED_FILE("Java file was found outside its question folder"),
    MISSING_FILE("Required Java file is missing"),
    MISSING_HEADER("Java file has no name/email header"),
    HEADER_MISMATCH("Java file header names a different student"),
    PROCESSING_ERROR("Unexpected error while arranging this submission");

    private final String description;

    AnomalyType(String description) {
        this.description = description;
    }

    public String description() {
        return description;
    }
}
