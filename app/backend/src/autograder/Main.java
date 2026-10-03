import java.io.File;

public class Main {

    public static void main(String[] args) {

        File submissions = new File(
                "C:\\Users\\sweem\\OneDrive - Singapore Management University\\Java-Auto-Grader-OOP\\data\\unzipped-student-sub");

        for (File student : submissions.listFiles()) {

            if (!student.isDirectory())
                continue;

            System.out.println(
                    "\n===== " + student.getName() + " =====");

            TesterRunner.testStudent(
                    student.getPath(),
                    "C:\\Users\\sweem\\OneDrive - Singapore Management University\\Java-Auto-Grader-OOP\\data\\Tester-Files");
        }
    }
}