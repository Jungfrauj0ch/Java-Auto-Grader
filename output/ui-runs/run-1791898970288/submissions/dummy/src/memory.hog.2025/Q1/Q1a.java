// Name: memory.hog.2025
// Email: memory.hog.2025@smu.edu.sg
// Dummy submission: fills memory forever, should be stopped by the -Xmx heap cap with 0.0

import java.util.*;

public class Q1a {

    public static ArrayList<String> getIsogramWords(ArrayList<String> inputs) {
        List<long[]> hog = new ArrayList<>();
        while (!inputs.isEmpty()) {
            hog.add(new long[1_000_000]);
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
