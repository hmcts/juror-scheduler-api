package uk.gov.hmcts.juror.scheduler.controllers;

import com.jayway.jsonpath.JsonPath;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.envers.AuditReader;
import org.hibernate.envers.AuditReaderFactory;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.junit.jupiter.SpringExtension;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import uk.gov.hmcts.juror.scheduler.api.model.job.details.api.APIJobPatch;
import uk.gov.hmcts.juror.scheduler.datastore.entity.TaskEntity;
import uk.gov.hmcts.juror.scheduler.datastore.entity.api.APIJobDetailsEntity;
import uk.gov.hmcts.juror.scheduler.datastore.model.Status;
import uk.gov.hmcts.juror.scheduler.datastore.repository.JobRepository;
import uk.gov.hmcts.juror.scheduler.datastore.repository.TaskRepository;

import java.util.concurrent.TimeUnit;

import static org.hamcrest.Matchers.greaterThan;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.http.HttpMethod.GET;
import static org.springframework.http.HttpMethod.PATCH;
import static org.springframework.http.HttpMethod.POST;
import static org.springframework.http.HttpMethod.PUT;
import static org.springframework.test.web.servlet.result.MockMvcResultHandlers.print;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static uk.gov.hmcts.juror.scheduler.testsupport.ConvertUtilIT.mapObjectToJson;
import static uk.gov.hmcts.juror.scheduler.testsupport.DataUtilIT.loginRequest;
import static uk.gov.hmcts.juror.scheduler.testsupport.DataUtilIT.updateJson;
import static uk.gov.hmcts.juror.scheduler.testsupport.ITestUtil.getNextUniqueJobKey;
import static uk.gov.hmcts.juror.scheduler.testsupport.ITestUtil.getTestDataAsStringFromFile;

@ExtendWith(SpringExtension.class)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
public class SchedulerIT extends AbstractIT {
    private String jwtAdmin;
    private String uniqueJobKey;

    private static final String URL_TASKS = "/tasks";
    private static final String PERFORMANCE_STATS_MESSAGE = "PASSED: auto_processed\n"
        + "PASSED: deferrals\n"
        + "PASSED: response_times_and_not_responded\n"
        + "PASSED: welsh_online_responses\n"
        + "PASSED: unprocessed_responses\n"
        + "PASSED: dbd_responses\n"
        + "PASSED: sitting_days_stats\n"
        + "PASSED: excusals\n"
        + "PASSED: service_stats\n"
        + "PASSED: thirdparty_online";

    private final EntityManagerFactory entityManagerFactory;
    private final JobRepository jobRepository;
    private final TaskRepository taskRepository;

    @LocalServerPort
    protected int port;

    @Autowired
    protected SchedulerIT(MockMvc mockMvc, EntityManagerFactory entityManagerFactory,
                          JobRepository jobRepository, TaskRepository taskRepository) {
        super(mockMvc);
        this.entityManagerFactory = entityManagerFactory;
        this.jobRepository = jobRepository;
        this.taskRepository = taskRepository;
    }

    @BeforeEach
    void init() throws Exception {
        jwtAdmin = generateJwt(loginRequest(ADMIN_EMAIL, ADMIN_PASSWORD_ENCRYPTED));
        uniqueJobKey = getNextUniqueJobKey();
    }

    @DisplayName("Schedule a new API job")
    @Test
    void scheduleANewApiJob() throws Exception {
        String payload = updateJson(getTestDataAsStringFromFile(API_DUMMY_CRON_JOB_JSON),
            "key",
            uniqueJobKey);

        mockMvcPerform(URL_JOBS_API, jwtAdmin, POST, payload).andExpect(status().isOk());

        mockMvcPerform("/job/" + uniqueJobKey, jwtAdmin, GET, "")
            .andExpect(status().isOk())
            .andExpect(jsonPath("$").isNotEmpty())
            .andExpect(jsonPath("$.key").value(uniqueJobKey));
    }

    @DisplayName("Cannot schedule a new API job with a 'key' value that already exists")
    @Test
    void cannotScheduleJobWithNonUniqueKey() throws Exception {
        String payload = updateJson(getTestDataAsStringFromFile(API_DUMMY_CRON_JOB_JSON),
            "key",
            uniqueJobKey);

        mockMvcPerform(URL_JOBS_API, jwtAdmin, POST, payload).andExpect(status().isOk());

        mockMvcPerform(URL_JOBS_API, jwtAdmin, POST, payload)
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$").isNotEmpty())
            .andExpect(jsonPath("$.code").value("KEY_ALREADY_IN_USE"))
            .andExpect(jsonPath("$.messages")
                .value("The key you have provided is already in use. " + "Please choice a unique key."));
    }

    @DisplayName("Attempt to get details of a job that does not exist and error message is returned")
    @Test
    void getDetailsOfAJobThatDoesNotExist() throws Exception {
        mockMvcPerform("/job/IDONOTEXIST", jwtAdmin, GET, "")
            .andExpect(status().isNotFound())
            .andExpect(jsonPath("$").isNotEmpty())
            .andExpect(jsonPath("$.code").value("NOT_FOUND"))
            .andExpect(jsonPath("$.messages")
                .value("The requested resource could not be located."));
    }

    @DisplayName("Get the tasks executed for a scheduled job")
    @Test
    void getJobTasks() throws Exception {
        String payload = updateJson(getTestDataAsStringFromFile(API_DUMMY_CRON_JOB_JSON),
            "key",
            uniqueJobKey);

        mockMvcPerform(URL_JOBS_API, jwtAdmin, POST, payload)
            .andExpect(status().isOk());

        //Give job a few seconds to execute the tasks as per the cron expression
        TimeUnit.SECONDS.sleep(3);

        String url = "/job/" + uniqueJobKey + URL_TASKS;
        mockMvcPerform(url, jwtAdmin, GET, "")
            .andExpect(status().isOk())
            .andExpect(jsonPath("$").isArray())
            .andExpect(jsonPath("$", hasSize(greaterThan(1))))
            .andExpect(jsonPath("$[1].job_key").value(uniqueJobKey)); //Validating against second task
    }

    @DisplayName("Disable and enable a scheduled job")
    @Test
    void disableAndEnableScheduledJob() throws Exception {
        String payload = updateJson(getTestDataAsStringFromFile(API_DUMMY_CRON_JOB_JSON),
            "key",
            uniqueJobKey);

        mockMvcPerform(URL_JOBS_API, jwtAdmin, POST, payload).andExpect(status().isOk());
        //Give job a few seconds to execute
        TimeUnit.SECONDS.sleep(30);

        String url = "/job/" + uniqueJobKey;
        int tasksCounter;
        MvcResult resultBefore;

        resultBefore = mockMvcPerform(url + URL_TASKS, jwtAdmin, GET, "")
            .andDo(print())
            .andExpect(status().isOk())
            .andExpect(jsonPath("$").isArray())
            .andReturn();
        tasksCounter = JsonPath.read(resultBefore.getResponse().getContentAsString(), "$.length()");

        // assert that tasks have been executed
        Assertions.assertTrue(tasksCounter > 0);

        mockMvcPerform(url + "/disable", jwtAdmin, PUT, "")
            .andExpect(status().isAccepted());

        MvcResult resultAfterDisable = mockMvcPerform(url + URL_TASKS, jwtAdmin, GET,
            "")
            .andExpect(status().isOk())
            .andExpect(jsonPath("$").isArray())
            .andReturn();

        //Get count of tasks executed
        Integer tasksExecutedBeforeReEnable = JsonPath.read(resultAfterDisable.getResponse().getContentAsString(),
            "$.length()");

        //Enable the job
        mockMvcPerform(url + "/enable", jwtAdmin, PUT, "")
            .andExpect(status().isAccepted());

        //Give job a few seconds to execute
        TimeUnit.SECONDS.sleep(30);

        //If the job has successfully resumed, there should now be more tasks executed
        mockMvcPerform(url + URL_TASKS, jwtAdmin, GET, "")
            .andExpect(status().isOk())
            .andExpect(jsonPath("$").isArray())
            .andExpect(jsonPath("$", hasSize(greaterThan(tasksExecutedBeforeReEnable))));
    }

    @DisplayName("Update a scheduled job")
    @Test
    void updatedScheduledJob() throws Exception {
        String payload = updateJson(getTestDataAsStringFromFile(API_DUMMY_CRON_JOB_JSON),
            "key",
            uniqueJobKey);

        mockMvcPerform(URL_JOBS_API, jwtAdmin, POST, payload).andExpect(status().isOk());

        APIJobPatch apiJobPatch = new APIJobPatch();
        apiJobPatch.setCronExpression("0 0 12 * * ?");

        mockMvcPerform("/job/" + uniqueJobKey, jwtAdmin, PATCH, mapObjectToJson(apiJobPatch))
            .andExpect(status().isOk());
    }

    @DisplayName("Search for a job using the job Key")
    @Test
    void searchForJobUsingJobKey() throws Exception {
        String payload = updateJson(getTestDataAsStringFromFile(API_DUMMY_CRON_JOB_JSON),
            "key",
            uniqueJobKey);

        mockMvcPerform(URL_JOBS_API, jwtAdmin, POST, payload)
            .andExpect(status().isOk());

        mockMvcPerform("/jobs/search?job_key=" + uniqueJobKey, jwtAdmin, GET, "")
            .andExpect(status().isOk());
    }

    @DisplayName("Persist long task messages in the live and audit tables")
    @Test
    void persistLongTaskMessages() throws Exception {
        String payload = updateJson(getTestDataAsStringFromFile(API_DUMMY_CRON_JOB_JSON),
            "key",
            uniqueJobKey);
        payload = updateJson(payload, "cron_expression", null);

        mockMvcPerform(URL_JOBS_API, jwtAdmin, POST, payload).andExpect(status().isOk());

        APIJobDetailsEntity job = jobRepository.findById(uniqueJobKey).orElseThrow();
        String postActionsMessage = "P".repeat(2500);
        TaskEntity task = taskRepository.saveAndFlush(TaskEntity.builder()
            .job(job)
            .status(Status.SUCCESS)
            .message(PERFORMANCE_STATS_MESSAGE)
            .postActionsMessage(postActionsMessage)
            .build());

        TaskEntity auditedTask = getLatestAuditRevision(task.getTaskId());
        Assertions.assertEquals(PERFORMANCE_STATS_MESSAGE, auditedTask.getMessage());
        Assertions.assertEquals(postActionsMessage, auditedTask.getPostActionsMessage());

        mockMvcPerform("/job/" + uniqueJobKey + "/task/" + task.getTaskId(), jwtAdmin, GET, "")
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.message").value(PERFORMANCE_STATS_MESSAGE))
            .andExpect(jsonPath("$.post_actions_message").value(postActionsMessage));
    }

    private TaskEntity getLatestAuditRevision(long taskId) {
        EntityManager entityManager = entityManagerFactory.createEntityManager();
        try {
            AuditReader auditReader = AuditReaderFactory.get(entityManager);
            Number revision = auditReader.getRevisions(TaskEntity.class, taskId).getLast();
            return auditReader.find(TaskEntity.class, taskId, revision);
        } finally {
            entityManager.close();
        }
    }
}
