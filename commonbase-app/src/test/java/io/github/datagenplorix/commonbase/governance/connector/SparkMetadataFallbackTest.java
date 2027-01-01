package io.github.datagenplorix.commonbase.governance.connector;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

/**
 * Unit coverage for the Spark 2.x metadata fallback in
 * {@link SparkMetadataConnector}: Spark 2.4's Thrift Server returns empty
 * {@code DatabaseMetaData.getTables/getColumns} results, so the connector
 * reads tables/views through {@code SHOW TABLES IN} and columns/types/comments
 * through {@code DESCRIBE TABLE}/{@code DESCRIBE FORMATTED}. No Spark cluster
 * is required for these mocked-JDBC tests; the opt-in
 * {@code RealBigDataEnvironmentTest} covers the real server path.
 */
class SparkMetadataFallbackTest {

    @Test
    void readsTablesViewsColumnsCommentsAndTypesFromSparkSql() throws Exception {
        Connection connection = mock(Connection.class);
        Statement statement = mock(Statement.class);
        when(connection.createStatement()).thenReturn(statement);
        ResultSet tables = resultSet(3, List.of(
                new String[] {"default", "orders", "false"},
                new String[] {"default", "orders_view", "false"},
                new String[] {"default", "tmp_view", "true"}));
        ResultSet orderColumns = resultSet(3, List.of(
                new String[] {"id", "int", "identifier"},
                new String[] {"amount", "decimal(10,2)", "amount value"},
                new String[] {"tags", "array<string>", "tags"},
                new String[] {"", "", ""},
                new String[] {"# Partition Information", "", ""},
                new String[] {"dt", "string", "partition column"},
                new String[] {"# col_name", "data_type", "comment"}));
        ResultSet orderDetails = resultSet(3, List.of(
                new String[] {"id", "int", "identifier"},
                new String[] {"", "", ""},
                new String[] {"# Detailed Table Information", "", ""},
                new String[] {"Database", "default", ""},
                new String[] {"Type", "MANAGED", ""},
                new String[] {"Comment", "orders table", ""}));
        ResultSet viewColumns = resultSet(3, List.of(
                new String[] {"id", "int", "identifier"},
                new String[] {"name", "string", "display name"}));
        ResultSet viewDetails = resultSet(3, List.of(
                new String[] {"id", "int", "identifier"},
                new String[] {"", "", ""},
                new String[] {"# Detailed Table Information", "", ""},
                new String[] {"Type", "VIEW", ""}));
        when(statement.executeQuery("SHOW TABLES IN `default`")).thenReturn(tables);
        when(statement.executeQuery("DESCRIBE TABLE `default`.`orders`")).thenReturn(orderColumns);
        when(statement.executeQuery("DESCRIBE FORMATTED `default`.`orders`")).thenReturn(orderDetails);
        when(statement.executeQuery("DESCRIBE TABLE `default`.`orders_view`")).thenReturn(viewColumns);
        when(statement.executeQuery("DESCRIBE FORMATTED `default`.`orders_view`")).thenReturn(viewDetails);

        SchemaMetadata metadata = new SparkMetadataConnector().readSparkSqlMetadata(connection, "default");

        assertThat(metadata.schema()).isEqualTo("default");
        assertThat(metadata.tables()).extracting(TableMetadata::name)
                .containsExactly("orders", "orders_view");
        TableMetadata orders = metadata.tables().get(0);
        assertThat(orders.type()).isEqualTo(TableMetadata.TABLE);
        assertThat(orders.comment()).isEqualTo("orders table");
        assertThat(orders.columns()).extracting(ColumnMetadata::name)
                .containsExactly("id", "amount", "tags");
        assertThat(orders.columns()).extracting(ColumnMetadata::dataType)
                .containsExactly("INT", "DECIMAL(10,2)", "ARRAY<STRING>");
        assertThat(orders.columns()).extracting(ColumnMetadata::comment)
                .containsExactly("identifier", "amount value", "tags");
        assertThat(orders.columns()).extracting(ColumnMetadata::ordinalPosition)
                .containsExactly(1, 2, 3);
        // DESCRIBE TABLE has no nullability information; never fabricate it.
        assertThat(orders.columns()).allSatisfy(column -> assertThat(column.nullable()).isNull());
        assertThat(orders.indexes()).isEmpty();
        // Partition columns after "# Partition Information" are not table columns.
        assertThat(orders.columns()).extracting(ColumnMetadata::name).doesNotContain("dt");

        TableMetadata view = metadata.tables().get(1);
        assertThat(view.type()).isEqualTo(TableMetadata.VIEW);
        assertThat(view.comment()).isNull();
        assertThat(view.columns()).extracting(ColumnMetadata::name).containsExactly("id", "name");
        assertThat(view.columns()).extracting(ColumnMetadata::dataType).containsExactly("INT", "STRING");
        assertThat(view.indexes()).isEmpty();

        verify(statement, never()).executeQuery("DESCRIBE TABLE `default`.`tmp_view`");
        verify(statement, never()).executeQuery("DESCRIBE FORMATTED `default`.`tmp_view`");
    }

    @Test
    void quotesSchemaAndTableIdentifiersInGeneratedSql() throws Exception {
        Connection connection = mock(Connection.class);
        Statement statement = mock(Statement.class);
        when(connection.createStatement()).thenReturn(statement);
        ResultSet tables = resultSet(3, List.<String[]>of(
                new String[] {"we`ird", "ta`ble", "false"}));
        ResultSet columns = resultSet(3, List.<String[]>of(
                new String[] {"id", "int", "identifier"}));
        ResultSet details = resultSet(3, List.of(
                new String[] {"# Detailed Table Information", "", ""},
                new String[] {"Type", "MANAGED", ""}));
        when(statement.executeQuery("SHOW TABLES IN `we``ird`")).thenReturn(tables);
        when(statement.executeQuery("DESCRIBE TABLE `we``ird`.`ta``ble`")).thenReturn(columns);
        when(statement.executeQuery("DESCRIBE FORMATTED `we``ird`.`ta``ble`")).thenReturn(details);

        SchemaMetadata metadata = new SparkMetadataConnector().readSparkSqlMetadata(connection, "we`ird");

        assertThat(metadata.schema()).isEqualTo("we`ird");
        assertThat(metadata.tables()).extracting(TableMetadata::name).containsExactly("ta`ble");
        verify(statement).executeQuery("DESCRIBE TABLE `we``ird`.`ta``ble`");
        verify(statement).executeQuery("DESCRIBE FORMATTED `we``ird`.`ta``ble`");
    }

    @Test
    void emptyShowTablesReturnsAnEmptySchema() throws Exception {
        Connection connection = mock(Connection.class);
        Statement statement = mock(Statement.class);
        when(connection.createStatement()).thenReturn(statement);
        ResultSet tables = resultSet(3, List.of());
        when(statement.executeQuery("SHOW TABLES IN `default`")).thenReturn(tables);

        SchemaMetadata metadata = new SparkMetadataConnector().readSparkSqlMetadata(connection, "default");

        assertThat(metadata.tables()).isEmpty();
        verify(statement, never()).executeQuery("DESCRIBE TABLE `default`.`unused`");
    }

    @Test
    void fallbackIsOnlyRequiredWhenJdbcMetadataIsEmptyOrHasColumnlessTables() {
        ColumnMetadata column = new ColumnMetadata("id", 1, "INT", true, null, null);
        TableMetadata complete = new TableMetadata("orders", TableMetadata.TABLE, null, List.of(column), List.of());
        TableMetadata columnless = new TableMetadata("empty", TableMetadata.TABLE, null, List.of(), List.of());

        assertThat(SparkMetadataConnector.requiresSqlFallback(null)).isTrue();
        assertThat(SparkMetadataConnector.requiresSqlFallback(new SchemaMetadata("default", List.of()))).isTrue();
        assertThat(SparkMetadataConnector.requiresSqlFallback(
                new SchemaMetadata("default", List.of(complete, columnless)))).isTrue();
        assertThat(SparkMetadataConnector.requiresSqlFallback(
                new SchemaMetadata("default", List.of(complete)))).isFalse();
    }

    /**
     * Minimal mocked ResultSet supporting the index-based getString/getBoolean
     * calls made by the fallback, including getMetaData().getColumnCount().
     */
    private static ResultSet resultSet(int columnCount, List<String[]> rows) throws SQLException {
        ResultSet resultSet = mock(ResultSet.class);
        AtomicInteger index = new AtomicInteger(-1);
        when(resultSet.next()).thenAnswer(invocation -> index.incrementAndGet() < rows.size());
        when(resultSet.getString(anyInt())).thenAnswer(invocation -> {
            int row = index.get();
            int column = (Integer) invocation.getArgument(0) - 1;
            if (row < 0 || row >= rows.size()) {
                return null;
            }
            String[] values = rows.get(row);
            return column >= 0 && column < values.length ? values[column] : null;
        });
        when(resultSet.getBoolean(anyInt())).thenAnswer(invocation -> {
            int row = index.get();
            int column = (Integer) invocation.getArgument(0) - 1;
            if (row < 0 || row >= rows.size()) {
                return false;
            }
            String[] values = rows.get(row);
            return column >= 0 && column < values.length && values[column] != null
                    && Boolean.parseBoolean(values[column]);
        });
        ResultSetMetaData metaData = mock(ResultSetMetaData.class);
        when(metaData.getColumnCount()).thenReturn(columnCount);
        when(resultSet.getMetaData()).thenReturn(metaData);
        return resultSet;
    }
}
