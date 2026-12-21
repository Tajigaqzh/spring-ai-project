show databases;


create database if not exists `mysql_test` default charset utf8mb4 collate utf8mb4_general_ci;


# drop database if exists `mysql_test`;

use `mysql_test`;

create table if not exists `user`
(
    `id`   int(11)      not null auto_increment primary key,
    `name` varchar(255) not null
) default charset utf8mb4
  collate utf8mb4_general_ci;


desc `user`;
show create table `user`;

alter table `user`
    add column `age` int(11) not null;

insert into `user` (`name`, `age`)
values ('张三', 18);


select user.id, user.name, user.age
from user;


update `user`
set `age` = 19
where `id` = 1;
select user.id, user.name, user.age
from user;

insert into `user` (`name`, `age`)
values ('李四', 20);


delete from `user`
where `id` = 2;

