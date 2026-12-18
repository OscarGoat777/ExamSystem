package local.exam;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.*;

@RestController
@RequestMapping("/api")
public class ExamController {
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final List<String> CLASS_NAMES = List.of("初一一班", "初一二班", "初一三班",
            "初二一班", "初二二班", "初二三班", "初三一班", "初三二班", "初三三班");
    private static final String STUDENT_DISPLAY_NAME =
            "COALESCE(NULLIF((SELECT p.display_name FROM student_profiles p WHERE p.student=u.id " +
            "ORDER BY p.id DESC LIMIT 1),''),u.username)";
    private final JdbcTemplate db;

    public ExamController(JdbcTemplate db) {
        this.db = db;
    }

    public static final class Account {
        public final long id;
        public final String username;
        public final String role;

        Account(long id, String username, String role) {
            this.id = id;
            this.username = username;
            this.role = role;
        }
    }
    public static final class Credentials {
        public String username;
        public String password;
        public String role;
        public String code;
    }
    public static final class ExamInput {
        public String title;
        public int minutes;
        public Long opensMs;
        public Long closesMs;
        public List<Integer> classIds;
    }
    public static final class ProfileInput {
        public String name;
        public int classId;
    }

    public static final class QuestionInput {
        public String prompt;
        public String a;
        public String b;
        public String c;
        public String d;
        public int correct;
        public String kind;
        public String expected;
        public List<String> images;
        public int points;
    }
    public static final class AnswerInput {
        public long question;
        public Integer choice;
        public String text;
    }

    @Bean
    ApplicationRunner firstTeacher(@Value("${EXAM_FIRST_TEACHER:}") String username,
                                   @Value("${EXAM_FIRST_PASSWORD:}") String password) {
        return args -> {
            if (!username.isBlank() && count("SELECT COUNT(*) FROM accounts WHERE role='TEACHER'") == 0) {
                createAccount(firstTeacherCredentials(username, password));
            }
        };
    }

    private static Credentials firstTeacherCredentials(String username, String password) {
        var credentials = new Credentials();
        credentials.username = username;
        credentials.password = password;
        credentials.role = "TEACHER";
        return credentials;
    }

    @PostMapping("/register")
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void register(@RequestBody Credentials input) {
        validateCredentials(input);
        if ("TEACHER".equals(input.role)) {
            require(input.code != null && input.code.matches("[A-Fa-f0-9]{32}"), "请输入有效的老师注册码");
            int updated = db.update("UPDATE teacher_invites SET used=TRUE " +
                        "WHERE code_hash=? AND used=FALSE AND expires_ms>?", digest(input.code.toUpperCase(Locale.ROOT)), now());
            require(updated == 1, "注册码无效、过期或已使用");
        }
        createAccount(input);
        if ("STUDENT".equals(input.role)) {
            db.update("INSERT INTO student_registrations(student,registered_ms) " +
                    "SELECT id,? FROM accounts WHERE username=?", now(), input.username.trim());
        }
    }

    @PostMapping("/login")
    public Account login(@RequestBody Credentials input, HttpServletRequest request) {
        validateCredentials(input);
        var rows = db.queryForList("SELECT id, username, role, password_hash FROM accounts WHERE username=? AND role=?",
                input.username.trim(), input.role);
        if (rows.isEmpty() || !matches(input.password, (String) rows.get(0).get("password_hash"))) {
            throw error(HttpStatus.UNAUTHORIZED, "账号、密码或登录身份不正确");
        }
        var row = rows.get(0);
        var account = new Account(number(row, "id"), (String) row.get("username"), (String) row.get("role"));
        var previous = request.getSession(false);
        if (previous != null) previous.invalidate();
        request.getSession().setAttribute("account", account);
        return account;
    }

    @GetMapping("/me")
    public Account me(HttpServletRequest request) {
        return account(request, null);
    }

    @GetMapping("/classes")
    public List<Map<String, Object>> classes(HttpServletRequest request) {
        account(request, null);
        var classes = new ArrayList<Map<String, Object>>();
        for (int i = 0; i < CLASS_NAMES.size(); i++) {
            classes.add(Map.of("id", i + 1, "name", CLASS_NAMES.get(i)));
        }
        return classes;
    }

    @GetMapping("/student/profile")
    public Map<String, Object> profile(HttpServletRequest request) {
        var student = account(request, "STUDENT");
        var rows = db.queryForList("SELECT display_name AS name,class_id FROM student_profiles " +
                "WHERE student=? ORDER BY id DESC LIMIT 1", student.id);
        if (rows.isEmpty()) return Map.of("username", student.username, "name", "", "class_id", 0);
        var profile = rows.get(0);
        profile.put("username", student.username);
        return profile;
    }

    @PostMapping("/student/profile")
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void saveProfile(@RequestBody ProfileInput input, HttpServletRequest request) {
        long student = account(request, "STUDENT").id;
        String name = checked(input.name, 60, "请输入姓名");
        require(validClass(input.classId), "请选择班级");
        lockStudent(student);
        db.update("INSERT INTO student_profiles(student,display_name,class_id,changed_ms) VALUES(?,?,?,?)",
                student, name, input.classId, now());
    }

    private void lockStudent(long student) {
        one("SELECT id FROM accounts WHERE id=? FOR UPDATE", student);
    }

    private static boolean validClass(Integer id) {
        return id != null && id > 0 && id <= CLASS_NAMES.size();
    }

    private static String classEligibility(String exam, String student, String at) {
        return "(NOT EXISTS (SELECT 1 FROM exam_classes target WHERE target.exam=" + exam + ") " +
                "OR EXISTS (SELECT 1 FROM exam_classes target WHERE target.exam=" + exam +
                " AND target.class_id=" + classAt(student, at) + "))";
    }

    private static String classAt(String student, String at) {
        return "(SELECT profile.class_id FROM student_profiles profile WHERE profile.student=" + student +
                " AND profile.changed_ms<=" + at + " ORDER BY profile.id DESC LIMIT 1)";
    }

    private static String resultClass(String at) {
        return "COALESCE(" + classAt("u.id", at) + "," + classAt("u.id", "9223372036854775807") + ")";
    }

    @PostMapping("/logout")
    public void logout(HttpServletRequest request) {
        var session = request.getSession(false);
        if (session != null) session.invalidate();
    }

    @PostMapping("/teacher/invites")
    public Map<String, Object> invite(HttpServletRequest request) {
        var teacher = account(request, "TEACHER");
        String code = HexFormat.of().withUpperCase().formatHex(RANDOM.generateSeed(16));
        long expires = now() + Duration.ofHours(24).toMillis();
        db.update("INSERT INTO teacher_invites(code_hash,issuer,expires_ms) VALUES(?,?,?)",
                digest(code), teacher.id, expires);
        return Map.of("code", code, "expires", expires);
    }

    @GetMapping("/teacher/exams")
    public List<Map<String, Object>> teacherExams(HttpServletRequest request) {
        long owner = account(request, "TEACHER").id;
        var exams = db.queryForList("SELECT e.id,e.title,e.minutes,e.published,w.opens_ms,w.closes_ms, " +
                "(SELECT COUNT(*) FROM questions q WHERE q.exam=e.id) AS question_count " +
                "FROM exams e LEFT JOIN exam_windows w ON w.exam=e.id WHERE e.owner=? " +
                "AND NOT EXISTS (SELECT 1 FROM deleted_exam_drafts d WHERE d.exam=e.id) ORDER BY e.id DESC", owner);
        var assigned = new HashMap<Long, List<Long>>();
        for (var row : db.queryForList("SELECT c.exam,c.class_id FROM exam_classes c " +
                "JOIN exams e ON e.id=c.exam WHERE e.owner=? " +
                "AND NOT EXISTS (SELECT 1 FROM deleted_exam_drafts d WHERE d.exam=e.id) ORDER BY c.class_id", owner)) {
            assigned.computeIfAbsent(number(row, "exam"), key -> new ArrayList<>()).add(number(row, "class_id"));
        }
        for (var exam : exams) {
            exam.put("class_ids", assigned.getOrDefault(number(exam, "id"), List.of()));
        }
        return exams;
    }

    @PostMapping("/teacher/exams")
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Map<String, Long> createExam(@RequestBody ExamInput input, HttpServletRequest request) {
        var teacher = account(request, "TEACHER");
        String title = checked(input.title, 120, "请输入试卷名称");
        require(input.minutes >= 1 && input.minutes <= 480, "考试时长须为 1 至 480 分钟");
        require(input.classIds != null && !input.classIds.isEmpty() && input.classIds.size() <= CLASS_NAMES.size()
                && input.classIds.stream().allMatch(ExamController::validClass), "请至少选择一个有效班级");
        var keys = new GeneratedKeyHolder();
        db.update(connection -> {
            var statement = connection.prepareStatement("INSERT INTO exams(owner,title,minutes) VALUES(?,?,?)",
                    java.sql.Statement.RETURN_GENERATED_KEYS);
            statement.setLong(1, teacher.id);
            statement.setString(2, title);
            statement.setInt(3, input.minutes);
            return statement;
        }, keys);
        long exam = Objects.requireNonNull(keys.getKey()).longValue();
        for (Integer classId : new LinkedHashSet<>(input.classIds)) {
            db.update("INSERT INTO exam_classes(exam,class_id) VALUES(?,?)", exam, classId);
        }
        saveWindow(exam, input);
        return Map.of("id", exam);
    }

    private void saveWindow(long exam, ExamInput input) {
        if (input.opensMs == null && input.closesMs == null) return;
        require(input.opensMs != null && input.closesMs != null && input.opensMs > 0
                && input.closesMs > input.opensMs && input.closesMs > now(), "截止时间必须晚于开始时间和当前时间");
        db.update("INSERT INTO exam_windows(exam,opens_ms,closes_ms) VALUES(?,?,?) " +
                "ON DUPLICATE KEY UPDATE opens_ms=?,closes_ms=?",
                exam, input.opensMs, input.closesMs, input.opensMs, input.closesMs);
    }

    @GetMapping("/teacher/exams/{id}/questions")
    public List<Map<String, Object>> teacherQuestions(@PathVariable long id, HttpServletRequest request) {
        owned(id, request, false);
        return db.queryForList("SELECT q.id,q.prompt,q.a,q.b,q.c,q.d,q.correct,q.points,COALESCE(c.kind,'SINGLE') AS kind,c.expected_text,c.images FROM questions q LEFT JOIN question_content c ON c.question=q.id WHERE q.exam=? ORDER BY q.id", id);
    }

    @PostMapping("/teacher/exams/{id}/questions")
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void addQuestion(@PathVariable long id, @RequestBody QuestionInput q, HttpServletRequest request) {
        require(!published(owned(id, request, true)), "已发布试卷不能修改");
        String kind = q.kind == null ? "SINGLE" : q.kind;
        require(Set.of("SINGLE", "MULTI", "FILL", "SHORT").contains(kind), "请选择题型");
        require(q.points >= 1 && q.points <= 100, "分值须为 1 至 100");
        boolean single = "SINGLE".equals(kind);
        boolean multiple = "MULTI".equals(kind);
        boolean options = single || multiple;
        require(!single || (q.correct >= 0 && q.correct <= 3), "请选择正确选项");
        require(!multiple || (q.correct > 0 && q.correct <= 15 && Integer.bitCount(q.correct) >= 2), "多选题至少需要两个正确选项");
        String a = options ? checked(q.a, 300, "请输入选项 A") : "";
        String b = options ? checked(q.b, 300, "请输入选项 B") : "";
        String c = options ? checked(q.c, 300, "请输入选项 C") : "";
        String d = options ? checked(q.d, 300, "请输入选项 D") : "";
        String images = validatedImages(q.images);
        String prompt = q.prompt == null ? "" : q.prompt.trim();
        require((!prompt.isEmpty() || images != null) && prompt.length() <= 1000, "请输入题干或粘贴图片");
        String expected = "FILL".equals(kind) ? checked(q.expected, 2000, "请输入填空答案") : null;
        var key = new GeneratedKeyHolder();
        db.update(connection -> {
            var statement = connection.prepareStatement(
                    "INSERT INTO questions(exam,prompt,a,b,c,d,correct,points) VALUES(?,?,?,?,?,?,?,?)",
                    java.sql.Statement.RETURN_GENERATED_KEYS);
            statement.setLong(1, id);
            statement.setString(2, prompt);
            statement.setString(3, a);
            statement.setString(4, b);
            statement.setString(5, c);
            statement.setString(6, d);
            statement.setInt(7, q.correct);
            statement.setInt(8, q.points);
            return statement;
        }, key);
        db.update("INSERT INTO question_content(question,kind,expected_text,images) VALUES(?,?,?,?)",
                Objects.requireNonNull(key.getKey()).longValue(), kind, expected, images);
    }

    private static String validatedImages(List<String> images) {
        if (images == null || images.isEmpty()) return null;
        require(images.size() <= 3, "每题最多 3 张图片");
        for (String image : images) {
            require(image != null && image.length() <= 1_400_000, "每张图片须小于 1 MB");
            int comma = image.indexOf(',');
            require(comma > 0 && Set.of("data:image/png;base64", "data:image/jpeg;base64",
                    "data:image/webp;base64", "data:image/gif;base64").contains(image.substring(0, comma)),
                    "图片须为 PNG、JPEG、WebP 或 GIF");
            try {
                byte[] bytes = Base64.getDecoder().decode(image.substring(comma + 1));
                require(bytes.length > 0 && bytes.length <= 1_048_576, "每张图片须小于 1 MB");
            } catch (IllegalArgumentException badImage) {
                throw error(HttpStatus.BAD_REQUEST, "图片数据无效");
            }
        }
        return String.join("\n", images);
    }

    @PostMapping("/teacher/exams/{id}/delete-draft")
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void deleteDraft(@PathVariable long id, HttpServletRequest request) {
        var exam = lockOwnedExam(id, request);
        require(!published(exam), "已发布试卷不能删除");
        db.update("INSERT INTO deleted_exam_drafts(exam,deleted_ms) VALUES(?,?) " +
                "ON DUPLICATE KEY UPDATE exam=exam", id, now());
    }

    @PostMapping("/teacher/exams/{id}/publish")
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void publish(@PathVariable long id, @RequestBody(required = false) ExamInput input, HttpServletRequest request) {
        if (published(owned(id, request, true))) return;
        if (input != null) saveWindow(id, input);
        require(count("SELECT COUNT(*) FROM questions WHERE exam=?", id) > 0, "请先添加题目");
        db.update("UPDATE exams SET published=TRUE WHERE id=?", id);
    }

    @GetMapping("/teacher/exams/{id}/results")
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public List<Map<String, Object>> teacherResults(@PathVariable long id, HttpServletRequest request) {
        owned(id, request, false);
        finalizeExpired("exam", id);
        var rows = db.queryForList("SELECT a.id,u.username,a.score,a.total,a.submitted_ms,FALSE AS absent," +
                STUDENT_DISPLAY_NAME + " AS student_name," + resultClass("a.submitted_ms") + " AS class_id FROM attempts a " +
                "JOIN accounts u ON u.id=a.student WHERE a.exam=? AND a.submitted_ms IS NOT NULL " +
                "UNION ALL SELECT NULL,u.username,0,(SELECT COALESCE(SUM(points),0) FROM questions WHERE exam=e.id)," +
                "NULL,TRUE," + STUDENT_DISPLAY_NAME + "," + resultClass("w.closes_ms-1") + " FROM exams e JOIN exam_windows w ON w.exam=e.id " +
                "CROSS JOIN accounts u LEFT JOIN student_registrations r ON r.student=u.id " +
                "LEFT JOIN attempts a ON a.exam=e.id AND a.student=u.id " +
                "WHERE e.id=? AND e.published=TRUE AND w.closes_ms<=? AND u.role='STUDENT' " +
                "AND a.id IS NULL AND (r.registered_ms IS NULL OR r.registered_ms<w.closes_ms) " +
                "AND " + classEligibility("e.id", "u.id", "w.closes_ms-1") + " " +
                "ORDER BY absent,submitted_ms DESC,username", id, id, now());
        for (var row : rows) {
            Object value = row.remove("class_id");
            if (value instanceof Number) {
                int classId = ((Number) value).intValue();
                if (validClass(classId)) row.put("class_name", CLASS_NAMES.get(classId - 1));
            }
        }
        return rows;
    }

    @GetMapping("/student/exams")
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public List<Map<String, Object>> studentExams(HttpServletRequest request) {
        long student = account(request, "STUDENT").id;
        finalizeExpired("student", student);
        long timestamp = now();
        var rows = db.queryForList("SELECT e.id,e.title,e.minutes,a.deadline_ms,a.submitted_ms,a.score,a.total," +
                "w.opens_ms,w.closes_ms,(a.id IS NULL AND w.closes_ms IS NOT NULL AND w.closes_ms<=? " +
                "AND (r.registered_ms IS NULL OR r.registered_ms<w.closes_ms)) AS absent," +
                "(SELECT COALESCE(SUM(q.points),0) FROM questions q WHERE q.exam=e.id) AS max_points " +
                "FROM exams e LEFT JOIN attempts a ON a.exam=e.id AND a.student=? " +
                "LEFT JOIN exam_windows w ON w.exam=e.id LEFT JOIN student_registrations r ON r.student=? " +
                "WHERE e.published=TRUE AND (a.id IS NOT NULL OR " +
                classEligibility("e.id", "?", "LEAST(?,COALESCE(w.closes_ms-1,?))") + ") ORDER BY e.id DESC",
                timestamp, student, student, student, timestamp, timestamp);
        for (var exam : rows) {
            if (isTrue(exam.get("absent"))) {
                exam.put("score", 0);
                exam.put("total", exam.get("max_points"));
            }
            exam.remove("max_points");
        }
        return rows;
    }

    @PostMapping("/student/exams/{id}/start")
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Map<String, Object> start(@PathVariable long id, HttpServletRequest request) {
        long student = account(request, "STUDENT").id;
        var exam = one("SELECT e.title,e.minutes,w.opens_ms,w.closes_ms FROM exams e " +
                "LEFT JOIN exam_windows w ON w.exam=e.id WHERE e.id=? AND e.published=TRUE", id);
        lockStudent(student);
        var previous = db.queryForList("SELECT * FROM attempts WHERE exam=? AND student=? FOR UPDATE", id, student);
        long time = now();
        if (previous.isEmpty()) {
            if (count("SELECT COUNT(*) FROM exams e WHERE e.id=? AND " + classEligibility("e.id", "?", "?"),
                    id, student, time) == 0) {
                throw error(HttpStatus.FORBIDDEN, "这份试卷未开放给你的班级");
            }
            require(exam.get("opens_ms") == null || number(exam, "opens_ms") <= time, "考试还未开放");
            require(exam.get("closes_ms") == null || number(exam, "closes_ms") > time, "考试开放时间已结束");
            long until = time + Duration.ofMinutes(number(exam, "minutes")).toMillis();
            if (exam.get("closes_ms") != null) until = Math.min(until, number(exam, "closes_ms"));
            db.update("INSERT INTO attempts(exam,student,deadline_ms) VALUES(?,?,?) " +
                    "ON DUPLICATE KEY UPDATE deadline_ms=deadline_ms", id, student, until);
        }
        var attempt = attempt(id, student);
        if (attempt.get("submitted_ms") == null && number(attempt, "deadline_ms") <= now()) {
            finish(attempt);
            attempt = attempt(id, student);
        }
        var response = new LinkedHashMap<String, Object>(attempt);
        response.put("title", exam.get("title"));
        response.put("server_ms", now());
        if (attempt.get("submitted_ms") == null) {
            response.put("questions", db.queryForList("SELECT q.id,q.prompt,q.a,q.b,q.c,q.d,q.points,r.choice,COALESCE(c.kind,'SINGLE') AS kind,c.images,t.answer_text FROM questions q " +
                        "LEFT JOIN question_content c ON c.question=q.id " +
                        "LEFT JOIN answers r ON r.question=q.id AND r.attempt=? LEFT JOIN written_answers t ON t.question=q.id AND t.attempt=? WHERE q.exam=? ORDER BY q.id", attempt.get("id"), attempt.get("id"), id));
        }
        return response;
    }

    @PostMapping("/student/exams/{id}/answer")
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void answer(@PathVariable long id, @RequestBody AnswerInput input, HttpServletRequest request) {
        var attempt = attempt(id, account(request, "STUDENT").id);
        require(attempt.get("submitted_ms") == null && number(attempt, "deadline_ms") > now(), "考试已结束");
        var question = one("SELECT COALESCE(c.kind,'SINGLE') AS kind FROM questions q LEFT JOIN question_content c " +
                "ON c.question=q.id WHERE q.id=? AND q.exam=?", input.question, id);
        boolean multiple = "MULTI".equals(question.get("kind"));
        if (multiple || "SINGLE".equals(question.get("kind"))) {
            require(input.choice != null && input.choice >= 0 && input.choice <= (multiple ? 15 : 3), "请选择有效选项");
            db.update("INSERT INTO answers(attempt,question,choice) VALUES(?,?,?) " +
                    "ON DUPLICATE KEY UPDATE choice=?", attempt.get("id"), input.question, input.choice, input.choice);
        } else {
            require(input.text != null && input.text.length() <= 4000, "答案最多 4000 字");
            db.update("INSERT INTO written_answers(attempt,question,answer_text) VALUES(?,?,?) " +
                    "ON DUPLICATE KEY UPDATE answer_text=?", attempt.get("id"), input.question, input.text, input.text);
        }
    }

    @PostMapping("/student/exams/{id}/submit")
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Map<String, Object> submit(@PathVariable long id, HttpServletRequest request) {
        long student = account(request, "STUDENT").id;
        var attempt = attempt(id, student);
        if (attempt.get("submitted_ms") == null) finish(attempt);
        return attempt(id, student);
    }

    private void finalizeExpired(String scope, long id) {
        var rows = db.queryForList(("SELECT * FROM attempts WHERE %s=? AND submitted_ms IS NULL AND deadline_ms<=? " +
                    "ORDER BY id FOR UPDATE").formatted(scope), id, now());
        for (var row : rows) finish(row);
    }

    @org.springframework.scheduling.annotation.Scheduled(fixedDelay = 2000)
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void submitExpired() {
        var rows = db.queryForList("SELECT * FROM attempts WHERE submitted_ms IS NULL AND deadline_ms<=? " +
                "ORDER BY id LIMIT 50 FOR UPDATE", now());
        for (var attempt : rows) finish(attempt);
    }

    @GetMapping("/teacher/exams/{id}/results/{attemptId}")
    public Map<String, Object> review(@PathVariable long id, @PathVariable long attemptId, HttpServletRequest request) {
        owned(id, request, false);
        var attempt = one("SELECT a.id,a.score,a.total,u.username," + STUDENT_DISPLAY_NAME +
                " AS student_name FROM attempts a JOIN accounts u ON u.id=a.student " +
                "WHERE a.id=? AND a.exam=? AND a.submitted_ms IS NOT NULL", attemptId, id);
        var questions = reviewQuestions(attemptId, id, true);
        for (var question : questions) {
            if (!"SHORT".equals(question.get("kind"))) question.put("awarded", automaticScore(question));
        }
        attempt.put("questions", questions);
        return attempt;
    }

    @PostMapping("/teacher/exams/{id}/results/{attemptId}")
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void submitReview(@PathVariable long id, @PathVariable long attemptId,
                             @RequestBody Map<Long, Integer> marks, HttpServletRequest request) {
        owned(id, request, false);
        var attempt = one("SELECT * FROM attempts WHERE id=? AND exam=? AND submitted_ms IS NOT NULL FOR UPDATE", attemptId, id);
        require(attempt.get("score") == null, "总成绩已发布");
        int score = 0;
        int shortCount = 0;
        for (var question : reviewQuestions(attemptId, id, false)) {
            if ("SHORT".equals(question.get("kind"))) {
                long questionId = number(question, "id");
                Integer mark = marks.get(questionId);
                require(mark != null && mark >= 0 && mark <= number(question, "points"), "请给每道简答题填写有效分数");
                db.update("INSERT INTO short_marks(attempt,question,points) VALUES(?,?,?)", attemptId, questionId, mark);
                score += mark;
                shortCount++;
            } else {
                score += automaticScore(question);
            }
        }
        require(shortCount > 0 && shortCount == marks.size(), "批阅题目与试卷不一致");
        db.update("UPDATE attempts SET score=? WHERE id=?", score, attemptId);
    }

    private List<Map<String, Object>> reviewQuestions(Object attempt, Object exam, boolean full) {
        String display = full ? "q.prompt,q.a,q.b,q.c,q.d,c.images," : "";
        return db.queryForList("SELECT " + display + "q.id,q.points,q.correct,COALESCE(c.kind,'SINGLE') AS kind," +
                "c.expected_text,r.choice,t.answer_text,m.points AS awarded FROM questions q " +
                "LEFT JOIN question_content c ON c.question=q.id " +
                "LEFT JOIN answers r ON r.question=q.id AND r.attempt=? " +
                "LEFT JOIN written_answers t ON t.question=q.id AND t.attempt=? " +
                "LEFT JOIN short_marks m ON m.question=q.id AND m.attempt=? WHERE q.exam=? ORDER BY q.id",
                attempt, attempt, attempt, exam);
    }

    private static int automaticScore(Map<String, Object> question) {
        int points = (int) number(question, "points");
        if ("SINGLE".equals(question.get("kind")) || "MULTI".equals(question.get("kind"))) {
            return question.get("choice") != null && number(question, "choice") == number(question, "correct") ? points : 0;
        }
        if (!"FILL".equals(question.get("kind")) || question.get("answer_text") == null) return 0;
        String answer = normalize((String) question.get("answer_text"));
        if (answer.isEmpty()) return 0;
        for (String variant : ((String) question.get("expected_text")).split("\\R")) {
            if (answer.equals(normalize(variant))) return points;
        }
        return 0;
    }

    private static String normalize(String value) {
        return java.text.Normalizer.normalize(value, java.text.Normalizer.Form.NFKC).strip().toLowerCase(Locale.ROOT);
    }

    private void finish(Map<String, Object> attempt) {
        int auto = 0;
        int total = 0;
        boolean needsReview = false;
        for (var question : reviewQuestions(attempt.get("id"), attempt.get("exam"), false)) {
            total += (int) number(question, "points");
            if ("SHORT".equals(question.get("kind"))) needsReview = true;
            else auto += automaticScore(question);
        }
        db.update("UPDATE attempts SET submitted_ms=?,score=?,total=? WHERE id=?",
                Math.min(now(), number(attempt, "deadline_ms")), needsReview ? null : auto, total, attempt.get("id"));
    }

    private Map<String, Object> attempt(long exam, long student) {
        return one("SELECT * FROM attempts WHERE exam=? AND student=? FOR UPDATE", exam, student);
    }

    private Map<String, Object> owned(long id, HttpServletRequest request, boolean lock) {
        var exam = lock ? lockOwnedExam(id, request)
                : one("SELECT * FROM exams WHERE id=? AND owner=?", id, account(request, "TEACHER").id);
        if (count("SELECT COUNT(*) FROM deleted_exam_drafts WHERE exam=?", id) != 0) {
            throw error(HttpStatus.NOT_FOUND, "试卷不存在");
        }
        return exam;
    }

    private Map<String, Object> lockOwnedExam(long id, HttpServletRequest request) {
        return one("SELECT * FROM exams WHERE id=? AND owner=? FOR UPDATE", id, account(request, "TEACHER").id);
    }

    private static boolean published(Map<String, Object> exam) {
        return isTrue(exam.get("published"));
    }

    private static boolean isTrue(Object value) {
        return Boolean.TRUE.equals(value) || value instanceof Number && ((Number) value).intValue() != 0;
    }

    private Map<String, Object> one(String sql, Object... parameters) {
        var rows = db.queryForList(sql, parameters);
        if (rows.isEmpty()) throw error(HttpStatus.NOT_FOUND, "记录不存在");
        return rows.get(0);
    }

    private int count(String sql, Object... parameters) {
        return Objects.requireNonNull(db.queryForObject(sql, Integer.class, parameters));
    }

    private static Account account(HttpServletRequest request, String role) {
        var session = request.getSession(false);
        if (session == null || !(session.getAttribute("account") instanceof Account)) {
            throw error(HttpStatus.UNAUTHORIZED, "请先登录");
        }
        var current = (Account) session.getAttribute("account");
        if (role != null && !role.equals(current.role)) {
            throw error(HttpStatus.FORBIDDEN, "当前身份无权操作");
        }
        return current;
    }

    private void createAccount(Credentials input) {
        validateCredentials(input);
        try {
            byte[] salt = RANDOM.generateSeed(16);
            String stored = HexFormat.of().formatHex(salt) + ":" + HexFormat.of().formatHex(derive(input.password, salt));
            db.update("INSERT INTO accounts(username,password_hash,role) VALUES(?,?,?)",
                    input.username.trim(), stored, input.role);
        } catch (org.springframework.dao.DuplicateKeyException ex) {
            throw error(HttpStatus.CONFLICT, "该用户名已被使用");
        }
    }

    private static void validateCredentials(Credentials input) {
        require("STUDENT".equals(input.role) || "TEACHER".equals(input.role), "请选择登录身份");
        checked(input.username, 64, "请输入用户名");
        require(input.password != null && input.password.length() >= 8 && input.password.length() <= 128,
                "密码须为 8 至 128 个字符");
    }

    private static String checked(String value, int max, String message) {
        require(value != null && !value.isBlank() && value.trim().length() <= max, message + "（最多 " + max + " 字）");
        return value.trim();
    }

    private static boolean matches(String password, String stored) {
        var fields = stored.split(":");
        var hex = HexFormat.of();
        return MessageDigest.isEqual(derive(password, hex.parseHex(fields[0])), hex.parseHex(fields[1]));
    }

    private static byte[] derive(String password, byte[] salt) {
        var key = new PBEKeySpec(password.toCharArray(), salt, 600_000, 256);
        try {
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(key).getEncoded();
        } catch (java.security.GeneralSecurityException ex) {
            throw new IllegalStateException(ex);
        } finally {
            key.clearPassword();
        }
    }

    private static String digest(String code) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(code.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static long number(Map<String, Object> row, String key) {
        return ((Number) row.get(key)).longValue();
    }

    private static long now() {
        return System.currentTimeMillis();
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw error(HttpStatus.BAD_REQUEST, message);
    }

    private static ResponseStatusException error(HttpStatus status, String message) {
        return new ResponseStatusException(status, message);
    }

    @ExceptionHandler(ResponseStatusException.class)
    public org.springframework.http.ResponseEntity<Map<String, String>> report(ResponseStatusException error) {
        return org.springframework.http.ResponseEntity.status(error.getStatusCode())
                .body(Map.of("message", Objects.requireNonNullElse(error.getReason(), "操作失败")));
    }
}
