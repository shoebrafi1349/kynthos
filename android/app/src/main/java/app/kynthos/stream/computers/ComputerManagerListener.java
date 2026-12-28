package app.kynthos.stream.computers;

import app.kynthos.stream.nvstream.http.ComputerDetails;

public interface ComputerManagerListener {
    void notifyComputerUpdated(ComputerDetails details);
}
