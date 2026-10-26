package ui.web;

import java.util.List;
import java.util.Locale;
import java.util.Set;

import rbac.Permission;
import rbac.User;

/**
 * Grading jobs: start one (always on the configured submissions and testers; the request body
 * must be empty), follow its progress events, cancel it, and list recent jobs.
 */
final class JobEndpoints {

    private final WebContext ctx;

    JobEndpoints(WebContext ctx) {
        this.ctx = ctx;
    }

    void register(ApiRouter router) {
        router.route("GET", "jobs", this::list);
        router.route("POST", "jobs", this::start);
        router.route("GET", "jobs/{jobId}", this::job);
        router.route("GET", "jobs/{jobId}/events", this::job);
        router.route("POST", "jobs/{jobId}/cancel", this::cancel);
    }

    private Reply list(ApiRequest request) {
        requireWholeClass(request.user(), Permission.RUN_GRADING);
        List<Json.Obj> jobs = ctx.jobs.recent().stream().map(j -> JsonViews.job(j.view())).toList();
        return Reply.json(Json.obj()
                .put("current", ctx.jobs.active().map(j -> JsonViews.job(j.view())).orElse(null))
                .put("jobs", jobs));
    }

    private Reply start(ApiRequest request) {
        User user = request.user();
        requireWholeClass(user, Permission.RUN_GRADING);
        // Nothing in the request may choose inputs or outputs: the body must be {}.
        request.allowOnly(Set.of());
        GradingJobs.Job job = ctx.jobs.submit(user.username());
        ctx.audit.record(user.username(), "job.start", job.id(), "queued");
        return Reply.json(202, Json.obj().put("job", JsonViews.job(job.view())));
    }

    private Reply job(ApiRequest request) {
        requireWholeClass(request.user(), Permission.RUN_GRADING);
        GradingJobs.Job job = find(request);
        long after = after(request);
        List<GradingJobs.Event> events = job.eventsAfter(after);
        long next = events.isEmpty() ? Math.min(after, job.lastSeq()) : events.get(events.size() - 1).seq();
        return Reply.json(Json.obj()
                .put("job", JsonViews.job(job.view()))
                .put("events", events.stream().map(JsonViews::jobEvent).toList())
                .put("next", next));
    }

    private Reply cancel(ApiRequest request) {
        User user = request.user();
        requireWholeClass(user, Permission.CANCEL_GRADING);
        GradingJobs.Job job = find(request);
        GradingJobs.CancelResult result = ctx.jobs.cancel(job);
        ctx.audit.record(user.username(), "job.cancel", job.id(), result.name().toLowerCase(Locale.ROOT));
        if (result == GradingJobs.CancelResult.SAVING) {
            throw ApiException.conflict("Saving has started, so this run can no longer be cancelled.");
        }
        if (result == GradingJobs.CancelResult.FINISHED) {
            throw ApiException.conflict("This job has already finished.");
        }
        return Reply.json(Json.obj().put("job", JsonViews.job(job.view())));
    }

    // Jobs use the complete configured class, so their logs and cancellation share that scope.
    private void requireWholeClass(User user, Permission permission) {
        ctx.policy.require(user, permission);
        if (!ctx.policy.scopeOf(user).allSections()) {
            throw ApiException.forbidden("Whole-class grading jobs require access to all sections.");
        }
    }

    private GradingJobs.Job find(ApiRequest request) {
        String id = request.param("jobId");
        if (!id.matches("job-[1-9]\\d{0,8}")) {
            throw ApiException.notFound("No grading job with that id.");
        }
        return ctx.jobs.find(id).orElseThrow(() -> ApiException.notFound("No grading job with that id."));
    }

    private static long after(ApiRequest request) {
        String text = request.query("after");
        if (text == null || text.isEmpty()) {
            return 0;
        }
        if (!text.matches("\\d{1,15}")) {
            throw ApiException.badRequest("'after' must be a non-negative whole number.");
        }
        return Long.parseLong(text);
    }
}
