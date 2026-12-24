package examples;

/** Loads the class its argument names, and prints its name: a class only the command line's -cp has (CliTest). */
public class LoadsNamed {
    public static void main(String[] args) throws Exception {
        System.out.println(Class.forName(args[0]).getName());
    }
}
