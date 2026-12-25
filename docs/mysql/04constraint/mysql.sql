use mysql_test;

-- 部门表
create table department
(
    id       int          not null primary key auto_increment comment '部门ID',
    name     varchar(100) not null unique comment '部门名称',
    location varchar(100) not null comment '办公地点'
) default charset utf8mb4
  collate utf8mb4_general_ci;

insert into department (name, location)
values ('研发部', '北京'),
       ('产品部', '上海'),
       ('市场部', '广州'),
       ('人力资源部', '杭州'),
       ('财务部', '成都');

-- 给已有员工表添加部门编号。此脚本针对尚未添加 department_id 的 employee 表执行一次。
alter table employee
    add column department_id int null comment '所属部门ID';

-- 按员工主键分配部门，让已有员工都关联到一个部门。
update employee
set department_id = mod(id - 1, 5) + 1;

alter table employee
    modify column department_id int not null comment '所属部门ID',
    add constraint fk_employee_department
        foreign key (department_id) references department (id)
            on update cascade
            on delete restrict;

-- 查看员工及所属部门
select e.id,
       e.name,
       e.work_number,
       e.department_id,
       d.name as department_name
from employee e
         join department d on d.id = e.department_id
order by e.id;



select e.id,
       e.name,
       d.name
from employee e
         join department d on d.id = e.department_id;


select e.id,
       e.name,
       d.name
from employee e
         inner join department d on d.id = e.department_id;


insert into department (name, location)
values ('测试部', '深圳'),
       ('后勤部', '深圳'),
       ('行政部', '上海');


select d.name,
       d.location,
       count(e.id) as employee_count
from employee e
         right join department d on d.id = e.department_id
group by d.name, d.location;



show index

