package dev.chunker.client.panel;

import java.util.UUID;
import java.util.concurrent.TimeUnit;

import dev.chunker.area.Selection;
import dev.chunker.network.PanelNetwork;
import dev.chunker.network.PanelProtocol.Action;
import dev.chunker.network.PanelProtocol.Job;
import dev.chunker.network.PanelProtocol.Request;
import dev.chunker.network.PanelProtocol.Result;
import dev.chunker.network.PanelProtocol.View;

public class PanelSession {

    private static int sequence;

    private View view;
    private Request pending;
    private Action prompt;
    private UUID confirmation;
    private long deadline;
    private long confirmUntil;
    private long noticeUntil;
    private String notice;
    private int refresh;

    public View view() {
        return view;
    }

    public boolean operator() {
        return view != null && view.operator();
    }

    public Job job(int dimension) {
        return view != null && view.dimension() == dimension ? view.job() : null;
    }

    public boolean waiting() {
        return pending != null && pending.action() != Action.STATUS;
    }

    public boolean current(int dimension) {
        return operator() && view.dimension() == dimension && !waiting();
    }

    public Action prompt() {
        return prompt;
    }

    public void dismiss(int dimension) {
        var token = confirmation;
        resetPrompt();
        if (token != null && operator()) {
            submit(new Request(++sequence, dimension, Action.DISMISS, token, 0, null));
        }
    }

    private void resetPrompt() {
        confirmation = null;
        prompt = null;
        notice = null;
    }

    public void notice(String message) {
        notice = message;
        noticeUntil = System.nanoTime() + TimeUnit.SECONDS.toNanos(4);
    }

    public String notice() {
        return notice != null && System.nanoTime() - noticeUntil < 0 ? notice : null;
    }

    public void action(Action action, int dimension, int value, Selection selection) {
        if (!operator() || waiting()) return;
        if (action == Action.REAL) {
            ask(Action.REAL, null);
            return;
        }
        Job job = job(dimension);
        if (job == null && (action == Action.LIMIT || action == Action.PAUSE
            || action == Action.RESUME
            || action == Action.CANCEL)) {
            notice("changed");
            return;
        }
        UUID token = job == null ? null : job.id();
        if (action == Action.CONFIRM) {
            if (prompt == null) return;
            if (prompt == Action.REAL) action = Action.REAL;
            token = confirmation;
        }
        resetPrompt();
        submit(new Request(++sequence, dimension, action, token, value, selection));
    }

    private void ask(Action action, UUID id) {
        prompt = action;
        confirmation = id;
        confirmUntil = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
    }

    private void submit(Request request) {
        pending = request;
        refresh = 10;
        deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        PanelNetwork.send(request);
    }

    public boolean tick(int dimension, boolean connected) {
        if (!connected) {
            view = null;
            pending = null;
            resetPrompt();
            return false;
        }
        if (prompt != null && System.nanoTime() - confirmUntil >= 0) {
            resetPrompt();
            notice("changed");
        }
        View response = PanelNetwork.poll();
        boolean updated = false;
        if (pending != null && response != null && response.serial() == pending.serial()) {
            var action = pending.action();
            pending = null;
            view = response;
            updated = true;
            var result = view.result();
            if (result == Result.CONFIRM) ask(action, view.confirmation());
            else if (result != Result.OK) notice(result.name());
            if (!view.operator()) resetPrompt();
        }
        if (pending != null && System.nanoTime() - deadline >= 0) {
            pending = null;
            view = null;
            notice("timeout");
        }
        if (pending == null && (--refresh <= 0 || view != null && view.dimension() != dimension)) {
            submit(new Request(++sequence, dimension, Action.STATUS, null, 0, null));
        }
        return updated;
    }
}
