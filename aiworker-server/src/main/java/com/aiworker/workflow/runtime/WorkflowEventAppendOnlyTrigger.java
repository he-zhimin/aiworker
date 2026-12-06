package com.aiworker.workflow.runtime;

import org.h2.api.Trigger;

import java.sql.Connection;
import java.sql.SQLException;

public class WorkflowEventAppendOnlyTrigger implements Trigger {

    @Override
    public void init(Connection connection, String schemaName, String triggerName,
                     String tableName, boolean before, int type) {
    }

    @Override
    public void fire(Connection connection, Object[] oldRow, Object[] newRow) throws SQLException {
        throw new SQLException("workflow run events are append-only", "45000");
    }

    @Override
    public void close() {
    }

    @Override
    public void remove() {
    }
}
