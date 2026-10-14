// Name: partial.hang.2025
// Email: partial.hang.2025@smu.edu.sg
// Dummy submission: passes test 1, then hangs on test 2, should time out with 1.0 (partial)

import java.util.*;

public class Q1a {

    public static ArrayList<String> getIsogramWords(ArrayList<String> inputs) {
        if (inputs.contains("zoe")) {
            while (!inputs.isEmpty()) {
            }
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
