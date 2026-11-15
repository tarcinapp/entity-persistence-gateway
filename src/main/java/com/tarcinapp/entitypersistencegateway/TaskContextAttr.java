package com.tarcinapp.entitypersistencegateway;

import com.networknt.schema.JsonSchema;

import lombok.Data;

/**
 * Exchange-attribute carrier populated by TaskResolution and consumed by
 * ValidateTaskRequestBody and AuthorizeRequest on exec/calc routes.
 */
@Data
public class TaskContextAttr {

    public static final String TASK_CONTEXT_ATTR = "TaskContextAttr";

    /** e.g. "merge" */
    private String taskName;

    /** "exec" or "calc" */
    private String taskFamily;

    /**
     * The controller name that resolved this task.
     * On base-generic routes this equals the controller key (e.g. "entities").
     * On kind-alias routes this equals the alias name (e.g. "books").
     */
    private String controllerName;

    /** Null means validation is inactive for this task. */
    private Boolean validationEnabled;

    /** Pre-compiled schema; null when no requestSchema is configured or validationEnabled=false. */
    private JsonSchema compiledSchema;
}
