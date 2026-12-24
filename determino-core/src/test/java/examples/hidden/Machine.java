package examples.hidden;

/** A public class whose subclasses inherit fields and arrays of the package-private {@link Part}. */
public class Machine {
    protected Part part;
    protected Part spare;
    protected Part[] parts = new Part[2];

    protected void setPart() {
        part = new Part();
    }

    protected void setSpare() {
        spare = new Part();
    }

    protected void setElement() {
        parts[1] = new Part();
    }
}
