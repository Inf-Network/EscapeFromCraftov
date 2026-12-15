package net.infnetwork.snowball.craftov.storage;

import net.infnetwork.snowball.craftov.profile.Profile;

import java.util.Objects;

/** Paper's legacy profile repairs that must run before an interrupted raid can be recovered. */
final class PaperDefaults {
    private static final int OLD_STEPS = 5;
    private static final int DEPLOY_AND_EXTRACT = (1 << 3) | (1 << 4);
    private static final long GUIDE_RELEASED = 1_794_403_071_000L;

    private PaperDefaults() {
    }

    static void normalize(Profile p) {
        // ProfileJson already keeps the model's initializers for null fields. Lists can still
        // contain the empty mail and claim records that Paper's ProfileService used to drop.
        p.mail.removeIf(Objects::isNull);
        p.claims.removeIf(claim -> claim == null || claim.item == null);
        p.insuranceResults.removeIf(result -> result == null || result.raid == null);
        p.knifeSkins.values().removeIf(Objects::isNull);
        p.knives.removeIf(Objects::isNull);
        if (p.unlockedOperators.isEmpty()) p.unlockedOperators = new Profile().unlockedOperators;

        // As in TutorialService.migrate, the first five bits predate the FOV step. Paper kept
        // only 20 reports, so a full history cannot tell us when the player started playing.
        int steps = Math.clamp(p.tutorialStep, 0, OLD_STEPS);
        p.tutorialMask |= (1 << steps) - 1;
        p.tutorialStep = 0;
        if (steps < OLD_STEPS && p.stat("extracts") > 0
                && (steps > 0 || p.tutorialMask == 0 && beganWithGuide(p))) {
            p.tutorialDone = false;
            p.tutorialMask |= DEPLOY_AND_EXTRACT;
        }
    }

    private static boolean beganWithGuide(Profile p) {
        return !p.reports.isEmpty() && p.reports.size() < 20
                && p.reports.stream().allMatch(report -> report != null && report.time >= GUIDE_RELEASED);
    }
}
