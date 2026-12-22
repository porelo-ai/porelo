package org.fuin.porelo.daemon;

import java.util.List;
import org.fuin.porelo.app.task.AllowSettingsRequest;
import org.fuin.porelo.app.task.CanStartRequest;
import org.fuin.porelo.app.task.CertifyRequest;
import org.fuin.porelo.app.task.CertifyStockRequest;
import org.fuin.porelo.app.task.ConfirmFirstStartRequest;
import org.fuin.porelo.app.task.DoneRequest;
import org.fuin.porelo.app.task.FirstStartRequest;
import org.fuin.porelo.app.task.HandInRequest;
import org.fuin.porelo.app.task.KeyStockRequest;
import org.fuin.porelo.app.task.LabelRequest;
import org.fuin.porelo.app.task.LiftStartsHoldRequest;
import org.fuin.porelo.app.task.LockRequest;
import org.fuin.porelo.app.task.LogArchiveRequest;
import org.fuin.porelo.app.task.LogBeforeRequest;
import org.fuin.porelo.app.task.PanicRequest;
import org.fuin.porelo.app.task.PrepareRequest;
import org.fuin.porelo.app.task.RecordCallsRequest;
import org.fuin.porelo.app.task.RecordsRequest;
import org.fuin.porelo.app.task.RemoveRequest;
import org.fuin.porelo.app.task.ReportRequest;
import org.fuin.porelo.app.task.ReportsRequest;
import org.fuin.porelo.app.task.ScreenBeforeRequest;
import org.fuin.porelo.app.task.ScreenRequest;
import org.fuin.porelo.app.task.ShowRequest;
import org.fuin.porelo.app.task.ShownContentRequest;
import org.fuin.porelo.app.task.ShownRequest;
import org.fuin.porelo.app.task.SignForRequest;
import org.fuin.porelo.app.task.StartRequest;
import org.fuin.porelo.app.task.StockRequest;
import org.fuin.porelo.app.task.TailRequest;
import org.fuin.porelo.app.task.TakeBackRequest;
import org.fuin.porelo.app.task.TaskRequest;
import org.fuin.porelo.app.task.VerifySignatureRequest;
import org.fuin.porelo.daemon.TypedMethods.RequestType;

/** The requests of the contract's task functions, each with its record and reading. */
final class TaskRequests {

    static final RequestType<NoRequest> LIST = NoRequest.type("List");
    static final RequestType<DoneRequest> DONE =
            new RequestType<>("Done", DoneRequest.class, DoneRequest::from);
    static final RequestType<ReportRequest> REPORT =
            new RequestType<>("Report", ReportRequest.class, ReportRequest::from);
    static final RequestType<ShowRequest> SHOW =
            new RequestType<>("Show", ShowRequest.class, ShowRequest::from);
    static final RequestType<TailRequest> TAIL =
            new RequestType<>("Tail", TailRequest.class, TailRequest::from);
    static final RequestType<ScreenRequest> SCREEN =
            new RequestType<>("Screen", ScreenRequest.class, ScreenRequest::from);
    static final RequestType<ScreenBeforeRequest> SCREEN_BEFORE =
            new RequestType<>("ScreenBefore", ScreenBeforeRequest.class, ScreenBeforeRequest::from);
    static final RequestType<HandInRequest> HAND_IN =
            new RequestType<>("HandIn", HandInRequest.class, HandInRequest::from);
    static final RequestType<ReportsRequest> REPORTS =
            new RequestType<>("Reports", ReportsRequest.class, ReportsRequest::from);
    static final RequestType<ShownRequest> SHOWN =
            new RequestType<>("Shown", ShownRequest.class, ShownRequest::from);
    static final RequestType<ShownContentRequest> SHOWN_CONTENT =
            new RequestType<>("ShownContent", ShownContentRequest.class, ShownContentRequest::from);
    static final RequestType<org.fuin.porelo.app.task.ResultRequest> RESULT =
            new RequestType<>(
                    "Result",
                    org.fuin.porelo.app.task.ResultRequest.class,
                    org.fuin.porelo.app.task.ResultRequest::from);
    static final RequestType<VerifySignatureRequest> VERIFY_SIGNATURE =
            new RequestType<>(
                    "VerifySignature", VerifySignatureRequest.class, VerifySignatureRequest::from);
    static final RequestType<NoRequest> WATCH = NoRequest.type("Watch");
    static final RequestType<NoRequest> DESCRIBE = NoRequest.type("Describe");
    static final RequestType<TaskRequest> REFRESH_TASK = task("RefreshTask");
    static final RequestType<TaskRequest> STOP = task("Stop");
    static final RequestType<RemoveRequest> REMOVE =
            new RequestType<>("Remove", RemoveRequest.class, RemoveRequest::from);
    static final RequestType<PanicRequest> PANIC =
            new RequestType<>("Panic", PanicRequest.class, PanicRequest::from);
    static final RequestType<LockRequest> LOCK =
            new RequestType<>("Lock", LockRequest.class, LockRequest::from);
    static final RequestType<LabelRequest> LABEL =
            new RequestType<>("Label", LabelRequest.class, LabelRequest::from);
    static final RequestType<TaskRequest> LOGS = task("Logs");
    static final RequestType<LogArchiveRequest> LOG_ARCHIVE =
            new RequestType<>("LogArchive", LogArchiveRequest.class, LogArchiveRequest::from);
    static final RequestType<TaskRequest> WORK_HELD = task("WorkHeld");
    static final RequestType<LogBeforeRequest> LOG_BEFORE =
            new RequestType<>("LogBefore", LogBeforeRequest.class, LogBeforeRequest::from);
    static final RequestType<TakeBackRequest> TAKE_BACK =
            new RequestType<>("TakeBack", TakeBackRequest.class, TakeBackRequest::from);
    static final RequestType<TaskRequest> HAND_INS = task("HandIns");
    static final RequestType<TaskRequest> USAGE = task("Usage");
    static final RequestType<RecordsRequest> RECORDS =
            new RequestType<>("Records", RecordsRequest.class, RecordsRequest::from);
    static final RequestType<RecordCallsRequest> RECORD_CALLS =
            new RequestType<>("RecordCalls", RecordCallsRequest.class, RecordCallsRequest::from);
    static final RequestType<LiftStartsHoldRequest> LIFT_STARTS_HOLD =
            new RequestType<>(
                    "LiftStartsHold", LiftStartsHoldRequest.class, LiftStartsHoldRequest::from);
    static final RequestType<SignForRequest> SIGN_FOR =
            new RequestType<>(
                    org.fuin.porelo.app.task.TaskMethodRights.SIGN_FOR,
                    SignForRequest.class,
                    SignForRequest::from);
    static final RequestType<StartRequest> START =
            new RequestType<>("Start", StartRequest.class, StartRequest::from);
    static final RequestType<CertifyRequest> CERTIFY =
            new RequestType<>("Certify", CertifyRequest.class, CertifyRequest::from);
    static final RequestType<KeyStockRequest> KEY_STOCK =
            new RequestType<>("KeyStock", KeyStockRequest.class, KeyStockRequest::from);
    static final RequestType<CertifyStockRequest> CERTIFY_STOCK =
            new RequestType<>("CertifyStock", CertifyStockRequest.class, CertifyStockRequest::from);
    static final RequestType<StockRequest> END_STOCK = stock("EndStock");
    static final RequestType<StockRequest> STOCK_LEFT = stock("StockLeft");
    static final RequestType<TaskRequest> BEGIN_RUN = task("BeginRun");
    static final RequestType<CanStartRequest> CAN_START =
            new RequestType<>("CanStart", CanStartRequest.class, CanStartRequest::from);
    static final RequestType<AllowSettingsRequest> ALLOW_SETTINGS =
            new RequestType<>(
                    "AllowSettings", AllowSettingsRequest.class, AllowSettingsRequest::from);
    static final RequestType<PrepareRequest> PREPARE =
            new RequestType<>("Prepare", PrepareRequest.class, PrepareRequest::from);
    static final RequestType<TaskRequest> IMAGE_SETTINGS = task("ImageSettings");
    static final RequestType<FirstStartRequest> FIRST_START =
            new RequestType<>("FirstStart", FirstStartRequest.class, FirstStartRequest::from);
    static final RequestType<ConfirmFirstStartRequest> CONFIRM_FIRST_START =
            new RequestType<>(
                    "ConfirmFirstStart",
                    ConfirmFirstStartRequest.class,
                    ConfirmFirstStartRequest::from);

    /** Every method of the part, each read as a record, in the contract's order. */
    static final List<RequestType<?>> ALL =
            List.of(
                    LIST,
                    LIFT_STARTS_HOLD,
                    DONE,
                    REPORT,
                    SIGN_FOR,
                    REPORTS,
                    SHOW,
                    SHOWN,
                    SHOWN_CONTENT,
                    RESULT,
                    VERIFY_SIGNATURE,
                    WATCH,
                    START,
                    CERTIFY,
                    KEY_STOCK,
                    CERTIFY_STOCK,
                    END_STOCK,
                    STOCK_LEFT,
                    BEGIN_RUN,
                    REFRESH_TASK,
                    STOP,
                    REMOVE,
                    PANIC,
                    LOCK,
                    CAN_START,
                    ALLOW_SETTINGS,
                    LABEL,
                    PREPARE,
                    LOGS,
                    LOG_ARCHIVE,
                    WORK_HELD,
                    IMAGE_SETTINGS,
                    TAIL,
                    LOG_BEFORE,
                    SCREEN,
                    SCREEN_BEFORE,
                    HAND_IN,
                    TAKE_BACK,
                    HAND_INS,
                    USAGE,
                    RECORDS,
                    RECORD_CALLS,
                    FIRST_START,
                    CONFIRM_FIRST_START,
                    DESCRIBE);

    private TaskRequests() {}

    /** The type of a method that names a key stock and nothing else. */
    private static RequestType<StockRequest> stock(final String method) {
        return new RequestType<>(method, StockRequest.class, StockRequest::from);
    }

    /** The type of a method that names a task and nothing else. */
    private static RequestType<TaskRequest> task(final String method) {
        return new RequestType<>(method, TaskRequest.class, TaskRequest::from);
    }
}
