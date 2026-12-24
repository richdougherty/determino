package examples.junit.composed;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import nz.rd.determino.junit.DeterminoSettings;

/** Settings of the user's own, standing for {@link DeterminoSettings}. */
@Target({ElementType.TYPE, ElementType.PACKAGE})
@Retention(RetentionPolicy.RUNTIME)
@DeterminoSettings(edition = "2026-12-minimal")
public @interface MinimalSettings {}
