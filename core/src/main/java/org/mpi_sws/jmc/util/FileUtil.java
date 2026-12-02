package org.mpi_sws.jmc.util;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.runtime.scheduling.SchedulingChoice;
import org.mpi_sws.jmc.runtime.scheduling.SchedulingChoiceValue;
import org.mpi_sws.jmc.runtime.scheduling.SchedulingChoiceValueFactory;

import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;

/**
 * Utility class for file operations related to storing and reading task schedules.
 *
 * <p>This class provides methods to store task schedules to a file and read them back, as well as
 * utility methods for file and path operations.
 */
public class FileUtil {

    private static final org.apache.logging.log4j.Logger LOGGER =
            org.apache.logging.log4j.LogManager.getLogger(FileUtil.class);

    /**
     * Stores the given content to a file at the specified path.
     *
     * <p>This method overwrites the file if it already exists and silently ignores any IOExceptions
     * that may occur during the operation.
     *
     * @param path the path to the file
     * @param content the content to store in the file
     */
    public static void unsafeStoreToFile(String path, String content) {
        try {
            Files.write(Paths.get(path), content.getBytes());
        } catch (IOException e) {
            LOGGER.error("Failed to store content to file: {}", path, e);
        }
    }

    /**
     * Creates a new file at the specified path, deleting it if it already exists.
     *
     * <p>This method returns a {@link FileOutputStream} for the created file.
     *
     * @param path the path to create the file at
     * @return a {@link FileOutputStream} for the created file, or null if an error occurs
     */
    public static FileOutputStream unsafeCreateFile(String path) {
        try {
            Path pPath = Paths.get(path);
            if (Files.exists(pPath)) {
                Files.delete(pPath);
            }
            return new FileOutputStream(path);
        } catch (IOException e) {
            LOGGER.error("Failed to create file at path: {}", path, e);
        }
        return null;
    }

    /** The marker file JMC writes into every report directory it creates or cleans. */
    public static final String REPORT_MARKER = ".jmc-report";

    /**
     * Why a report directory must not be cleaned: it exists, is not empty, and does not carry {@link #REPORT_MARKER}
     * (JMC did not create it), unless {@code wipe} is set.
     *
     * @param path the report directory
     * @param wipe whether the user asked for an unmarked directory to be cleaned anyway
     * @return the refusal's message, or {@code null} if the directory may be used
     */
    public static String reportPathRefusal(String path, boolean wipe) {
        Path p = Paths.get(path);
        if (wipe || !Files.isDirectory(p) || Files.exists(p.resolve(REPORT_MARKER))) {
            return null;
        }
        try (java.util.stream.Stream<Path> entries = Files.list(p)) {
            if (entries.findAny().isEmpty()) {
                return null;
            }
        } catch (IOException e) {
            return "report directory " + p + " cannot be read: " + e;
        }
        return "report directory " + p + " is not empty and has no " + REPORT_MARKER + " file, so it was not created"
                + " by JMC; its files would be deleted at the start of the run. Give a new or empty directory, or pass"
                + " --wipe-report-dir (the wipeReportPath configuration) to have its files deleted.";
    }

    /**
     * Marks a report directory that is about to be used, before anything is written into it: creates it with
     * {@link #REPORT_MARKER} if it is absent, adds the marker if it is empty. Deletes nothing; a non-empty directory is
     * left as it is (its clean-up, {@link #ensureReportPath}, decides).
     *
     * @param path the report directory
     */
    public static void markReportPath(String path) {
        Path p = Paths.get(path);
        try {
            boolean empty;
            if (!Files.exists(p)) {
                Files.createDirectories(p);
                empty = true;
            } else if (Files.isDirectory(p)) {
                try (java.util.stream.Stream<Path> entries = Files.list(p)) {
                    empty = entries.findAny().isEmpty();
                }
            } else {
                return;
            }
            if (empty) {
                Files.createFile(p.resolve(REPORT_MARKER));
            }
        } catch (IOException e) {
            e.printStackTrace();
        }
    }

    /**
     * Prepares a report directory: creates it (with {@link #REPORT_MARKER}) when it is absent or empty; in a directory
     * carrying the marker, deletes the entries other than the marker, exactly the ones {@link #unsafeEnsurePath}
     * deletes; refuses a non-empty directory without the marker unless {@code wipe} is set (then it is cleaned and
     * marked).
     *
     * @param path the report directory
     * @param wipe whether an unmarked non-empty directory is cleaned anyway
     * @throws IllegalStateException with {@link #reportPathRefusal}'s message if the directory is refused
     */
    public static void ensureReportPath(String path, boolean wipe) {
        String refusal = reportPathRefusal(path, wipe);
        if (refusal != null) {
            throw new IllegalStateException(refusal);
        }
        Path p = Paths.get(path);
        try {
            if (Files.isDirectory(p)) {
                try (java.util.stream.Stream<Path> entries = Files.list(p)) {
                    entries.filter(e -> !e.getFileName().toString().equals(REPORT_MARKER)).forEach(e -> {
                        try {
                            Files.delete(e);
                        } catch (IOException x) {
                            x.printStackTrace();
                        }
                    });
                }
            } else {
                Files.deleteIfExists(p);
            }
            Files.createDirectories(p);
            Path marker = p.resolve(REPORT_MARKER);
            if (!Files.exists(marker)) {
                Files.createFile(marker);
            }
        } catch (IOException e) {
            e.printStackTrace();
        }
    }

    /**
     * Ensure the path exists, creating it if it does not.
     *
     * <p>Deletes the contents of the path if it already exists.
     *
     * @param path the path to ensure
     */
    public static void unsafeEnsurePath(String path) {
        try {
            Path pPath = Paths.get(path);
            if (Files.exists(pPath) && Files.isDirectory(pPath)) {
                Files.list(pPath)
                        .forEach(
                                (p) -> {
                                    try {
                                        Files.delete(p);
                                    } catch (IOException e) {
                                        e.printStackTrace();
                                    }
                                });
            }
            Files.deleteIfExists(pPath);
            Files.createDirectories(pPath);
        } catch (IOException e) {
            e.printStackTrace();
        }
    }

    /**
     * Stores the task schedule to a file in JSON format.
     *
     * <p>This method serializes the list of {@link SchedulingChoice} objects into a JSON array and
     * writes it to the specified file path.
     *
     * @param filePath the path to the file where the schedule will be stored
     * @param taskSchedule the list of scheduling choices to store
     * @throws JmcCheckerException if an error occurs while writing to the file
     */
    public static void storeTaskSchedule(
            String filePath, List<? extends SchedulingChoice<?>> taskSchedule)
            throws JmcCheckerException {
        JsonArray schedule = new JsonArray();
        for (SchedulingChoice<?> choice : taskSchedule) {
            JsonObject choiceJson = new JsonObject();
            choiceJson.addProperty("taskId", choice.getTaskId());
            choiceJson.addProperty("isBlockTask", choice.isBlockTask());
            choiceJson.addProperty("isBlockExecution", choice.isBlockExecution());
            SchedulingChoiceValue value = choice.getValue();
            if (value != null) {
                JsonObject valueObject = new JsonObject();
                valueObject.addProperty("type", value.type());
                valueObject.add("content", value.toJson());
                choiceJson.add("value", valueObject);
            }
            schedule.add(choiceJson);
        }
        JsonObject scheduleJson = new JsonObject();
        scheduleJson.add("schedule", schedule);
        try {
            Files.writeString(Paths.get(filePath), scheduleJson.toString());
        } catch (IOException e) {
            throw new JmcCheckerException("Failed to store task schedule to file: " + filePath, e);
        }
    }

    /**
     * Reads a task schedule from a JSON file.
     *
     * <p>This method reads the content of the specified file, parses it as JSON, and constructs a
     * list of {@link SchedulingChoice} objects based on the parsed data.
     *
     * @param filePath the path to the file containing the task schedule
     * @return a list of scheduling choices read from the file
     * @throws JmcCheckerException if an error occurs while reading or parsing the file
     */
    public static List<SchedulingChoice<?>> readTaskSchedule(String filePath)
            throws JmcCheckerException {
        try {
            String content = Files.readString(Paths.get(filePath));
            JsonObject jsonObject = JsonParser.parseString(content).getAsJsonObject();
            JsonArray scheduleArray = jsonObject.getAsJsonArray("schedule");
            List<SchedulingChoice<?>> out = new ArrayList<>();
            for (int i = 0; i < scheduleArray.size(); i++) {
                JsonObject choiceJson = scheduleArray.get(i).getAsJsonObject();
                JsonElement taskIdJson = choiceJson.get("taskId");
                Long taskId = null;
                if (!taskIdJson.isJsonNull()) {
                    taskId = taskIdJson.getAsLong();
                }
                boolean isBlockTask = choiceJson.get("isBlockTask").getAsBoolean();
                if (isBlockTask) {
                    out.add(SchedulingChoice.blockTask(taskId));
                    continue;
                }
                boolean isBlockExecution = choiceJson.get("isBlockExecution").getAsBoolean();
                if (isBlockExecution) {
                    out.add(SchedulingChoice.blockExecution());
                    continue;
                }
                if (!choiceJson.has("value")) {
                    out.add(SchedulingChoice.task(taskId));
                    continue;
                }
                JsonObject valueJson = choiceJson.getAsJsonObject("value");
                String choiceValueType = valueJson.get("type").getAsString();
                if (!SchedulingChoiceValueFactory.containsType(choiceValueType)) {
                    throw new JmcCheckerException(
                            "No adapter registered for type: " + choiceValueType);
                }
                // The content is stored inside the value object, next to its type.
                JsonElement valueContent = valueJson.get("content");
                if (valueContent == null) {
                    throw new JmcCheckerException(
                            "Scheduling choice of task " + taskId + " in " + filePath
                                    + ": its value of type " + choiceValueType + " has no content");
                }
                SchedulingChoiceValue value =
                        SchedulingChoiceValueFactory.create(choiceValueType, valueContent);
                out.add(SchedulingChoice.task(taskId, value));
            }
            return out;
        } catch (IOException e) {
            throw new JmcCheckerException("Failed to read task schedule from file: " + filePath, e);
        }
    }
}
