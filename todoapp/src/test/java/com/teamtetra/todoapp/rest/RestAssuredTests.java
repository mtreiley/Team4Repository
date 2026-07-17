package com.teamtetra.todoapp.rest;

import static io.restassured.RestAssured.*;
import static org.hamcrest.Matchers.*;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.TestPropertySource;

import com.teamtetra.todoapp.entity.Subtask;
import com.teamtetra.todoapp.entity.User;
import com.teamtetra.todoapp.entity.Todo;
import com.teamtetra.todoapp.repo.SubtaskRepo;
import com.teamtetra.todoapp.repo.TodoRepo;
import com.teamtetra.todoapp.repo.UserRepo;

import io.restassured.RestAssured;
import io.restassured.http.ContentType;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestPropertySource(locations = "classpath:test.properties")
public class RestAssuredTests {

    // Make sure you save the random port the web server is running on in a variable
    @LocalServerPort private int port;

    // Inject repos to control DB state directly
    @Autowired
    private UserRepo userRepo;
    @Autowired
    private TodoRepo todoRepo;
    @Autowired
    private SubtaskRepo subtaskRepo;

    // Shared test objects — initialised fresh before each test in setup()
    private User testUser;
    private Todo testTodo;
    private Subtask testSubtask;
    private String token;

    @BeforeEach
    void setup() {
        // we can specify where we want all of our requests to be sent
        RestAssured.baseURI = "http://localhost";
        // we can specify the port for the requests
        RestAssured.port = port;

        // Wipe all data before each test — guaranteed clean slate
        subtaskRepo.deleteAll();
        todoRepo.deleteAll();
        userRepo.deleteAll();

        // Pre-seed a user so login/todo tests have someone to work with
        testUser = new User();
        testUser.setUsername("T3ster");
        testUser.setPassword("P0ssword");
        userRepo.save(testUser);

        testTodo = new Todo();
        testTodo.setUserId(testUser.getUserId());
        testTodo.setTitle("Implement my REST assured test");
        testTodo.setCompleted(false);
        Todo savedTodo = todoRepo.save(testTodo);

        testSubtask = new Subtask();
        testSubtask.setTitle("wash dishes");
        testSubtask.setTodoId(savedTodo.getTodoId());
        testSubtask.setCompleted(false);
        subtaskRepo.save(testSubtask);

        // Log in once and store the token — available to all tests via the token field
        token = given()
            .contentType(ContentType.JSON)
            .body(testUser)
        .when()
            .post("/login")
        .then()
            .statusCode(200)
            .extract().asString(); // response body is the raw JWT string
    }
    
    //--------------------------
    //       User tests
    //--------------------------
    @Test
    void registerTest() {

        // Use a different username than testUser ("T3ster") to avoid duplicate conflict
        User newUser = new User();
        newUser.setUsername("NewUser1");
        newUser.setPassword("P0ssword");

        // Register the user
        given()
            .contentType(ContentType.JSON)
            .body(newUser)
        .when()
            .post("/register")
        .then()
            .statusCode(201);

        // Prove the user exists in the database by logging in with those credentials
        given()
            .contentType(ContentType.JSON)
            .body(newUser)
        .when()
            .post("/login")
        .then()
            .statusCode(200);
    }

    @Test
    void loginTest() {
        given()
            .contentType(ContentType.JSON)
            .body(testUser)
        .when()
            .post("/login")
        .then()
            .statusCode(200);
    }

    @Test // Wrong password returns 400
    void loginWrongPasswordReturns400() {
        User bad = new User();
        bad.setUsername("T3ster");
        bad.setPassword("Wr0ngOne");

        given()
            .contentType(ContentType.JSON)
            .body(bad)
        .when()
            .post("/login")
        .then()
            .statusCode(400)
            .body(equalTo("Invalid username or password"));
    }

    @Test // Non-existent user returns 400
    void loginNonExistentUserReturns400() {
        User ghost = new User();
        ghost.setUsername("Ghost1");
        ghost.setPassword("P0ssword");

        given()
            .contentType(ContentType.JSON)
            .body(ghost)
        .when()
            .post("/login")
        .then()
            .statusCode(400)
            .body(equalTo("Invalid username or password"));
    }

    @Test // Duplicate username returns 400
    void registerDuplicateUsernameReturns400() {
        User duplicate = new User();
        duplicate.setUsername("T3ster"); // already exists from setup()
        duplicate.setPassword("P0ssword");

        given()
            .contentType(ContentType.JSON)
            .body(duplicate)
        .when()
            .post("/register")
        .then()
            .statusCode(400)
            .body(equalTo("Username must be unique"));
    }

    @Test // Username too short returns 400
    void registerShortUsernameReturns400() {
        User user = new User();
        user.setUsername("Ab1"); // less than 5 characters
        user.setPassword("P0ssword");

        given()
            .contentType(ContentType.JSON)
            .body(user)
        .when()
            .post("/register")
        .then()
            .statusCode(400)
            .body(equalTo("Username should be between 5 and 15 characters"));
    }

    @Test // Weak password returns 400
    void registerWeakPasswordReturns400() {
        User user = new User();
        user.setUsername("Valid1");
        user.setPassword("alllowercase"); // missing uppercase and digit

        given()
            .contentType(ContentType.JSON)
            .body(user)
        .when()
            .post("/register")
        .then()
            .statusCode(400)
            .body(equalTo("Password requires all special characters"));
    }

    //--------------------------
    //       To-do tests
    //--------------------------
    @Test // Add todo and verify it shows up in GET
    void addTodoTest() {
        Todo newTodo = new Todo();
        newTodo.setTitle("Brand new todo");
        newTodo.setCompleted(false);

        // Create it
        given()
            .contentType(ContentType.JSON)
            .header("Authorization", "Bearer " + token)
            .body(newTodo)
        .when()
            .post("/todo")
        .then()
            .statusCode(201);

        // Verify it exists in the database via GET
        given()
            .header("Authorization", "Bearer " + token)
        .when()
            .get("/todo")
        .then()
            .statusCode(200)
            .body("title", hasItem("Brand new todo"));
    }

    @Test // Update todo and verify the change persists
    void updateTodoTest() {
        testTodo.setTitle("This is a new title");
        testTodo.setCompleted(true);

        given()
            .contentType(ContentType.JSON)
            .header("Authorization", "Bearer " + token)
            .body(testTodo)
        .when()
            .put("/todo")
        .then()
            .statusCode(200);

        // Verify the update persisted
        given()
            .header("Authorization", "Bearer " + token)
        .when()
            .get("/todo")
        .then()
            .statusCode(200)
            .body("[0].title", equalTo("This is a new title"))
            .body("[0].completed", equalTo(true));
    }

    @Test // Get todos — validate payload structure
    void getTodoTest() {
        given()
            .header("Authorization", "Bearer " + token)
        .when()
            .get("/todo")
        .then()
            .statusCode(200)
            .body("[0].todoId", notNullValue())
            .body("[0].title", equalTo("Implement my REST assured test"))
            .body("[0].completed", equalTo(false))
            .body("[0].userId", equalTo(testUser.getUserId().intValue()));
    }

    @Test // Delete todo and verify it's gone
    void deleteTodoTest() {
        given()
            .contentType(ContentType.JSON)
            .header("Authorization", "Bearer " + token)
            .body(testTodo)
        .when()
            .delete("/todo")
        .then()
            .statusCode(200);

        // GET should now fail because no todos remain for this user
        given()
            .header("Authorization", "Bearer " + token)
        .when()
            .get("/todo")
        .then()
            .statusCode(400);
    }

    @Test // No auth token → 401
    void getTodoNoTokenReturns401() {
        given()
            .contentType(ContentType.JSON)
        .when()
            .get("/todo")
        .then()
            .statusCode(401)
            .body(equalTo("Missing or malformed Authorization header"));
    }

    @Test // Delete non-existent todo → 400
    void deleteNonExistentTodoReturns400() {
        Todo ghost = new Todo();
        ghost.setTodoId(99999L);

        given()
            .contentType(ContentType.JSON)
            .header("Authorization", "Bearer " + token)
            .body(ghost)
        .when()
            .delete("/todo")
        .then()
            .statusCode(400)
            .body(equalTo("Could not find matching todo id"));
    }

    //subtask get post delete put

    @Test // Add subtask and verify it shows up in GET
    void addSubtaskTest() {
        Subtask newSub = new Subtask();
        newSub.setTitle("Buy groceries");
        newSub.setTodoId(testTodo.getTodoId());
        newSub.setCompleted(false);

        // Create it
        given()
            .contentType(ContentType.JSON)
            .header("Authorization", "Bearer " + token)
            .body(newSub)
        .when()
            .post("/subtask")
        .then()
            .statusCode(201);

        // Verify it exists via GET
        given()
            .header("Authorization", "Bearer " + token)
            .queryParam("todoId", testTodo.getTodoId())
        .when()
            .get("/subtask")
        .then()
            .statusCode(200)
            .body("title", hasItem("Buy groceries"));
    }

    @Test // Update subtask and verify the change persists
    void updateSubtaskTest() {
        testSubtask.setTitle("new Title!");
        testSubtask.setCompleted(true);

        given()
            .contentType(ContentType.JSON)
            .header("Authorization", "Bearer " + token)
            .body(testSubtask)
        .when()
            .put("/subtask")
        .then()
            .statusCode(200);

        // Verify the update persisted
        given()
            .header("Authorization", "Bearer " + token)
            .queryParam("todoId", testTodo.getTodoId())
        .when()
            .get("/subtask")
        .then()
            .statusCode(200)
            .body("[0].title", equalTo("new Title!"))
            .body("[0].completed", equalTo(true));
    }

    @Test // Get subtasks — validate payload structure
    void getSubtaskTest() {
        given()
            .header("Authorization", "Bearer " + token)
            .queryParam("todoId", testTodo.getTodoId())
        .when()
            .get("/subtask")
        .then()
            .statusCode(200)
            .body("[0].subtaskId", notNullValue())
            .body("[0].title", equalTo("wash dishes"))
            .body("[0].completed", equalTo(false))
            .body("[0].todoId", equalTo(testTodo.getTodoId().intValue()));
    }

    @Test // Delete subtask and verify it's gone
    void deleteSubtaskTest() {
        given()
            .contentType(ContentType.JSON)
            .header("Authorization", "Bearer " + token)
            .body(testSubtask)
        .when()
            .delete("/subtask")
        .then()
            .statusCode(200);

        // Verify it's gone — should return empty list
        given()
            .header("Authorization", "Bearer " + token)
            .queryParam("todoId", testTodo.getTodoId())
        .when()
            .get("/subtask")
        .then()
            .statusCode(200)
            .body("size()", equalTo(0));
    }

    @Test // Add subtask to non-existent todo → 400
    void addSubtaskInvalidTodoReturns400() {
        Subtask orphan = new Subtask();
        orphan.setTitle("Orphan");
        orphan.setTodoId(99999L);
        orphan.setCompleted(false);

        given()
            .contentType(ContentType.JSON)
            .header("Authorization", "Bearer " + token)
            .body(orphan)
        .when()
            .post("/subtask")
        .then()
            .statusCode(400)
            .body(equalTo("Could not find matching todo id"));
    }

    @Test // Delete non-existent subtask → 400
    void deleteNonExistentSubtaskReturns400() {
        Subtask ghost = new Subtask();
        ghost.setSubtaskId(99999L);

        given()
            .contentType(ContentType.JSON)
            .header("Authorization", "Bearer " + token)
            .body(ghost)
        .when()
            .delete("/subtask")
        .then()
            .statusCode(400)
            .body(equalTo("Could not find matching subtask id"));
    }
}