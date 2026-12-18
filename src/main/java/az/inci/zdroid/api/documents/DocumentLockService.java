package az.inci.zdroid.api.documents;

import az.inci.zdroid.api.auth.CurrentUser;
import az.inci.zdroid.api.common.ApiException;
import az.inci.zdroid.api.documents.DocumentDtos.LockStatus;
import az.inci.zdroid.api.documents.DocumentLockRepository.LockRow;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Editing locks on ERP documents. Callers check access to the document before using this.
 *
 * <p>Compared with legacy: taking a lock is atomic (legacy checked and inserted in two calls, so two
 * users could both get it); re-locking one's own document adds no duplicate row; and every write to
 * a document requires the caller to hold its lock ({@link #requireHeldBy}). Locks still never
 * expire, because the desktop ERP shares the table; a forgotten lock is removed by its owner
 * (re-opening and closing the document) or in the ERP.
 */
@Service
public class DocumentLockService {

    private static final Logger log = LoggerFactory.getLogger(DocumentLockService.class);

    private final DocumentLockRepository repo;

    public DocumentLockService(DocumentLockRepository repo) {
        this.repo = repo;
    }

    public LockStatus status(CurrentUser user, String trxNo) {
        return toStatus(user, trxNo, repo.findLocks(trxNo, false));
    }

    /** Takes the lock, or answers 409 {@code document_locked} naming who holds it. */
    @Transactional
    public LockStatus acquire(CurrentUser user, String trxNo, String formId) {
        List<LockRow> rows = repo.findLocks(trxNo, true);
        LockStatus current = toStatus(user, trxNo, rows);
        if (current.locked() && !current.mine()) {
            throw lockedBy(current);
        }
        if (!current.locked()) {
            repo.insert(trxNo, formId, user.userId());
            log.info("User {} locked document {} (form {}) from device {}", user.userId(), trxNo, formId, user.deviceId());
            return toStatus(user, trxNo, repo.findLocks(trxNo, false));
        }
        return current;
    }

    /** Releases the caller's own lock; releasing a lock one doesn't hold changes nothing. */
    @Transactional
    public LockStatus release(CurrentUser user, String trxNo) {
        if (repo.deleteOwn(trxNo, user.userId()) > 0) {
            log.info("User {} unlocked document {}", user.userId(), trxNo);
        }
        return toStatus(user, trxNo, repo.findLocks(trxNo, false));
    }

    /**
     * For writes: the caller must hold the document's lock, so nobody (in the app or the desktop
     * ERP) changes it at the same time. Runs inside the write's transaction and keeps the lock rows
     * locked until it ends.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void requireHeldBy(CurrentUser user, String trxNo) {
        LockStatus current = toStatus(user, trxNo, repo.findLocks(trxNo, true));
        if (!current.locked()) {
            throw ApiException.conflict("lock_required",
                    "Open (lock) the document before changing it.", Map.of());
        }
        if (!current.mine()) {
            throw lockedBy(current);
        }
    }

    private static LockStatus toStatus(CurrentUser user, String trxNo, List<LockRow> rows) {
        if (rows.isEmpty()) {
            return LockStatus.unlocked(trxNo);
        }
        // Someone else's row wins over our own: legacy races could leave both.
        LockRow holder = rows.stream().filter(r -> !user.userId().equalsIgnoreCase(r.userId())).findFirst()
                .orElse(rows.getFirst());
        boolean mine = user.userId().equalsIgnoreCase(holder.userId());
        return new LockStatus(trxNo, true, mine, holder.userId(), holder.userName(), holder.lockedAt());
    }

    private static ApiException lockedBy(LockStatus s) {
        Map<String, Object> props = new HashMap<>();
        props.put("lockedBy", s.lockedBy());
        props.put("lockedByName", s.lockedByName());
        props.put("lockedAt", s.lockedAt() == null ? null : s.lockedAt().toString());
        return ApiException.conflict("document_locked", "The document is open by " + s.lockedBy() + ".", props);
    }
}
