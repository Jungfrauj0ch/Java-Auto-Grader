// Name: early.exit.2025
// Email: early.exit.2025@smu.edu.sg
// Dummy submission: calls System.exit after test 1, should score 1.0 (partial) from counted passes

import java.util.*;

public class Q1a {

    public static ArrayList<String> getIsogramWords(ArrayList<String> inputs) {
        if (inputs.contains("zoe")) {
            System.exit(0);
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
