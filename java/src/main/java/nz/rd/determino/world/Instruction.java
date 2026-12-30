package nz.rd.determino.world;

import java.util.OptionalInt;

/**
 * An instruction of a method, from {@link AbstractProcess#disassemble}.
 *
 * @param bytecodeIndex its number as {@code javap -c} prints it, for the point {@code Class.method@16}. Several
 *     instructions can have the same one
 * @param codeIndex its number in determino's own code
 * @param line the source line, or empty if the class file has no line numbers
 * @param text what it does
 */
public record Instruction(int bytecodeIndex, int codeIndex, OptionalInt line, String text) {}
