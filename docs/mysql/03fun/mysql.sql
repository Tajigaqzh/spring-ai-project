use mysql_test;

########################  函数  #############################
select * from employee;

-- 字符串函数

# CONCAT
select concat('hello', ' ', 'world') as 'hello world';


# LOWER
select lower('Hello World') as 'lower case';

# UPPER
select upper('Hello World') as 'upper case';

# LENGTH
select length('Hello World') as 'length';

# SUBSTRING
select substring('Hello World', 1, 5) as 'substring';

# REPLACE
select replace('Hello World', 'World', 'MySQL') as 'replaced';

# LPAD
select lpad('Hello World', 20, '0') as 'left padded';

# RPAD
select rpad('Hello World', 20, '0') as 'right padded';

# LEFT
select left('Hello World', 5) as 'left';

# RIGHT
select right('Hello World', 5) as 'right';

# SUBSTRING
select substring('Hello World', 1, 5) as 'substring';


-- 数值函数
select abs(-10) as 'absolute value';
select round(10.5) as 'rounded value';
select floor(10.5) as 'floor value';
select ceil(10.5) as 'ceil value';
select truncate(10.5, 0) as 'truncated value';
select power(2, 3) as 'power value';
select sqrt(16) as 'square root value';
select mod(10, 3) as 'mod value';
select pi() as 'pi value';
select rand() as 'random value';
select round(10.5, 0) as 'rounded value';
select round(10.5, 1) as 'rounded value';
select round(10.5, 2) as 'rounded value';


-- 日期函数
select now() as 'current date and time'; -- 当前日期和时间
select curdate() as 'current date'; -- 当前日期
select curtime() as 'current time'; -- 当前时间
select date('2023-04-01') as 'date'; -- 日期
select TIME('12:34:56') as 'time'; -- 时间
select TIMESTAMP('2023-04-01 12:34:56') as 'timestamp'; -- 时间戳
select YEAR('2023-04-01') as 'year';
select MONTH('2023-04-01') as 'month';
select DAY('2023-04-01') as 'day';
select HOUR('12:34:56') as 'hour';
select MINUTE('12:34:56') as 'minute';
select SECOND('12:34:56') as 'second';
select DATE_ADD('2023-04-01', INTERVAL 1 DAY) as 'date add';
select DATE_SUB('2023-04-01', INTERVAL 1 DAY) as 'date sub';


### 约束

-- 非空约束 NOT NULL 约束列的值不能为空
-- 唯一约束 UNIQUE 约束列的值必须唯一
-- 主键约束 PRIMARY KEY 约束列的值必须唯一且不能为空
-- 外键约束 FOREIGN KEY 约束列的值必须与另一个表的列的值匹配
-- 默认约束 DEFAULT 约束列的值在插入新行时，如果未指定值，则使用默认值
-- 检查约束 CHECK 约束列的值必须满足指定的条件


