package dev.spotlock.ai.model;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

final class Ranking {
    record Score(boolean noShow, double probability) {
        Score {
            if (!Double.isFinite(probability) || probability < 0 || probability > 1) {
                throw new IllegalArgumentException("Invalid probability");
            }
        }
    }

    private Ranking() {}

    // Probability a random no-show outranks a random attendee. Ties get half credit.
    static double auc(List<Score> scores) {
        var sorted = new ArrayList<>(scores);
        sorted.sort(Comparator.comparingDouble(Score::probability));
        long attendees = 0;
        double wins = 0;
        int i = 0;
        while (i < sorted.size()) {
            double probability = sorted.get(i).probability();
            int tiedAttendees = 0;
            int tiedNoShows = 0;
            do {
                if (sorted.get(i++).noShow()) {
                    tiedNoShows++;
                } else {
                    tiedAttendees++;
                }
            } while (i < sorted.size() && sorted.get(i).probability() == probability);
            wins += tiedNoShows * (attendees + tiedAttendees * 0.5);
            attendees += tiedAttendees;
        }
        if (attendees == 0 || attendees == sorted.size()) {
            throw new IllegalArgumentException("ROC AUC needs both outcomes");
        }
        return wins / (attendees * (sorted.size() - attendees));
    }
}
