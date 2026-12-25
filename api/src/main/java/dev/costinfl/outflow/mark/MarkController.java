package dev.costinfl.outflow.mark;

import dev.costinfl.outflow.mark.Mark.Color;
import dev.costinfl.outflow.mark.Mark.Icon;
import dev.costinfl.outflow.mark.MarkService.MarkChoice;
import dev.costinfl.outflow.txn.TransactionQueries;
import dev.costinfl.outflow.txn.TransactionView;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;
import java.util.function.Supplier;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@Tag(name = "marks")
public class MarkController {

    private static final String JSON = MediaType.APPLICATION_JSON_VALUE;

    public record MarkStyle(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "1–40 characters, unique") String name,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) Color color,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) Icon icon) {}

    public record SetMark(
            @Schema(description = "Absent = take the mark off") Long markId,
            @Schema(description = "All from this person or shop, now and in future imports; else only this transaction")
            boolean applyToMerchant) {}

    public record TransactionMarks(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) MarkChoice choice,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "Transactions from the same person or shop, this one included")
            int similar) {}

    public record MarkChange(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) TransactionView transaction,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "Send it to .../mark/undo to go back") MarkChoice before) {}

    private final MarkService marks;
    private final TransactionQueries transactions;
    private final JdbcTemplate jdbc;

    public MarkController(MarkService marks, TransactionQueries transactions, JdbcTemplate jdbc) {
        this.marks = marks;
        this.transactions = transactions;
        this.jdbc = jdbc;
    }

    @GetMapping(path = "/api/marks", produces = JSON)
    public List<Mark> marks() {
        return marks.list();
    }

    @PostMapping(path = "/api/marks", consumes = JSON, produces = JSON)
    public Mark createMark(@RequestBody MarkStyle body) {
        return checked(() -> marks.create(body.name(), body.color(), body.icon()));
    }

    @PutMapping(path = "/api/marks/{id}", consumes = JSON, produces = JSON)
    public Mark editMark(@PathVariable long id, @RequestBody MarkStyle body) {
        return checked(() -> marks.edit(id, body.name(), body.color(), body.icon()))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "No mark " + id));
    }

    /** One of the user's own; it comes off everything it is on. */
    @DeleteMapping("/api/marks/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteMark(@PathVariable long id) {
        checked(() -> {
            marks.delete(id);
            return null;
        });
    }

    /** Takes the mark off a person or shop. */
    @DeleteMapping("/api/merchants/{id}/mark")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void unmarkMerchant(@PathVariable long id) {
        if (jdbc.queryForObject("SELECT count(*) FROM merchant WHERE id = ?", Integer.class, id) == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No merchant " + id);
        }
        marks.setMerchant(id, null);
    }

    @GetMapping(path = "/api/transactions/{id}/mark", produces = JSON)
    public TransactionMarks transactionMark(@PathVariable long id) {
        requireTransaction(id);
        return new TransactionMarks(marks.choice(id), marks.similar(id));
    }

    @PutMapping(path = "/api/transactions/{id}/mark", consumes = JSON, produces = JSON)
    public MarkChange setMark(@PathVariable long id, @RequestBody SetMark body) {
        requireTransaction(id);
        var before = checked(() -> marks.set(id, body.markId(), body.applyToMerchant()));
        return new MarkChange(requireTransaction(id), before);
    }

    @PostMapping(path = "/api/transactions/{id}/mark/undo", consumes = JSON, produces = JSON)
    public TransactionView undoMark(@PathVariable long id, @RequestBody MarkChoice before) {
        requireTransaction(id);
        checked(() -> {
            marks.restore(id, before);
            return null;
        });
        return requireTransaction(id);
    }

    private TransactionView requireTransaction(long id) {
        return transactions.find(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "No transaction " + id));
    }

    private static <T> T checked(Supplier<T> action) {
        try {
            return action.get();
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
        } catch (IllegalStateException e) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, e.getMessage());
        }
    }
}
