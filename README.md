包含BlackBox2的插件示例



开发时 建议目录结构
```
|app/
|Bcore/
|**box-plugins/** (将项目克隆到这里)
|-- build.gradlew
|-- ...
|build.gradle
| ...
```

注意 boxplugin.json的id一定要和zip文件名一致 例如 "id":"test" 那么就要test.zip，后续会解决