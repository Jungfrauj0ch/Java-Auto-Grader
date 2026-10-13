// Name: scanner.wait.2025
// Email: scanner.wait.2025@smu.edu.sg
// Dummy submission: waits for keyboard input, should fail fast with 0.0 instead of hanging

import java.util.*;

public class Q1a {

    public static ArrayList<String> getIsogramWords(ArrayList<String> inputs) {
        String typed = new Scanner(System.in).nextLine();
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
