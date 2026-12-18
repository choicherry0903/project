-- 업무 행을 읽지 않고 스키마별 테이블·열·제약·인덱스·RLS 설정의 일치 여부를 확인한다.
WITH tables AS (
    SELECT oid,relname,relrowsecurity,relforcerowsecurity
    FROM pg_class WHERE relnamespace='interior_cms'::regnamespace AND relkind='r'
), details AS (
    SELECT 'table' kind, concat_ws('|',relname,relrowsecurity,relforcerowsecurity) item FROM tables
    UNION ALL
    SELECT 'column',concat_ws('|',t.relname,a.attname,format_type(a.atttypid,a.atttypmod),a.attnotnull,
                              a.attidentity,a.attgenerated,pg_get_expr(d.adbin,d.adrelid))
    FROM tables t JOIN pg_attribute a ON a.attrelid=t.oid
    LEFT JOIN pg_attrdef d ON d.adrelid=t.oid AND a.attnum=d.adnum
    WHERE a.attnum>0 AND NOT a.attisdropped
    UNION ALL
    SELECT 'constraint',concat_ws('|',t.relname,c.contype,pg_get_constraintdef(c.oid),c.convalidated)
    FROM tables t JOIN pg_constraint c ON c.conrelid=t.oid
    UNION ALL
    SELECT 'index',concat_ws('|',t.relname,pg_get_indexdef(i.indexrelid)) FROM tables t JOIN pg_index i ON i.indrelid=t.oid
    UNION ALL
    SELECT 'policy',concat_ws('|',t.relname,p.polname,p.polcmd,pg_get_expr(p.polqual,t.oid),pg_get_expr(p.polwithcheck,t.oid))
    FROM tables t JOIN pg_policy p ON p.polrelid=t.oid
)
SELECT kind, count(*) n, md5(string_agg(item,chr(10) ORDER BY item COLLATE "C")) signature
FROM details GROUP BY kind ORDER BY kind
