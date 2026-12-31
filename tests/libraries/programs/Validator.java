import jakarta.validation.*;
import jakarta.validation.constraints.*;
import java.util.*;

public class Validator {
    record P(@NotBlank String name, @Min(18) int age, @Email String mail, @Size(max = 2) List<@NotNull String> tags) { }

    public static void main(String[] a) {
        java.util.logging.LogManager.getLogManager().reset();
        Locale.setDefault(Locale.ENGLISH);
        try (ValidatorFactory f = Validation.buildDefaultValidatorFactory()) {
            var v = f.getValidator();
            System.out.println(v.validate(new P("a", 20, "a@b.c", List.of("x"))).size());
            v.validate(new P(" ", 3, "no", Arrays.asList("x", null, "y"))).stream().map(c -> c.getPropertyPath() + ": " + c.getMessage()).sorted().forEach(System.out::println);
        }
    }
}
