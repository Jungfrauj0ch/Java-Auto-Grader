// Name: print.spam.2025
// Email: print.spam.2025@smu.edu.sg
// Dummy submission: prints forever, should time out with 0.0 without freezing the grader

import java.util.*;

public class Q1a {

    public static ArrayList<String> getIsogramWords(ArrayList<String> inputs) {
        while (!inputs.isEmpty()) {
            System.out.println("spam spam spam spam");
        }
        ArrayList<String> result = new ArrayList<>();
        for (String word : inputs) {
            String lower = word.toLowerCase();
            boolean isogram = true;
            for (int i = 0; i < lower.length(); i++) {
                if (lower.indexOf(lower.charAt(i), i + 1) >= 0) {
                    isogram = false;
                }
            }
            if (isogram) {
                result.add(word);
            }
        }
        return result;
    }
}
