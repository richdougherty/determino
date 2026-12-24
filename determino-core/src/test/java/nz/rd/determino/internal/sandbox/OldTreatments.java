package nz.rd.determino.internal.sandbox;

import nz.rd.determino.internal.scope.Treatment;

/** A view as the four switches of the old internal record, which tests that compare with the old tables keep. */
final class OldTreatments {
    private OldTreatments() {}

    static Treatment of(ClassView v) {
        return new Treatment(v.ownCopy(), v.steppedInside(), v.callSynchronises(), v.useChecked());
    }
}
